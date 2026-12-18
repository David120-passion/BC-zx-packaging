using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

using Entity = System.Collections.Generic.Dictionary<string, object>;

internal sealed partial class MigrationRunner
{
    private static readonly UTF8Encoding Utf8 = new UTF8Encoding(false);
    private readonly JavaScriptSerializer json = new JavaScriptSerializer { MaxJsonLength = Int32.MaxValue };
    private readonly Action<string> log;
    private Process bridge;
    private StreamWriter input;
    private int requestId;

    private MigrationRunner(Action<string> log)
    {
        this.log = log;
    }

    public static int Run(string source, string output, string sdk, Action<string> log)
    {
        return new MigrationRunner(log).Migrate(source, output, sdk);
    }

    private int Migrate(string source, string output, string sdk)
    {
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("输出目录已存在");
        Manifest manifest;
        using (var reader = new StreamReader(Resource("MigrationManifest.json"), Utf8))
            manifest = json.Deserialize<Manifest>(reader.ReadToEnd());

        var files = Directory.GetFiles(source, "*.ezd")
            .Where(file => String.Equals(Path.GetExtension(file), ".ezd", StringComparison.OrdinalIgnoreCase))
            .OrderBy(file => file, StringComparer.OrdinalIgnoreCase).ToArray();
        bool originalNames = MatchesSet(files, Prefix, manifest.mappingsByPrefix);
        bool recipeNames = MatchesSet(files, RecipeKey, manifest.mappingsByRecipe);
        if (!originalNames && !recipeNames)
            throw new IOException("请选择 8 个原始导出模板，或包含 R1 至 R4 正面和侧面各一份的模板文件夹。");
        Func<string, string> templateKey = originalNames ? (Func<string, string>)Prefix : RecipeKey;
        var mappings = originalNames ? manifest.mappingsByPrefix : manifest.mappingsByRecipe;

        var results = new List<Entity>();
        var report = Data("source", source, "sdk", sdk, "sdkTestMode", false, "files", results,
            "method", "lmc1_ChangeEntName / lmc1_SaveEntLibToFile and SDK reload",
            "mappings", mappings);
        Directory.CreateDirectory(output);
        string stage = Path.Combine(Path.GetTempPath(), "iol-ezd-migrate-" + Guid.NewGuid().ToString("N"));
        var artifacts = new List<string>();
        try
        {
            Directory.CreateDirectory(stage);
            string exe = Path.Combine(stage, "EzdMigrationBridge.exe");
            artifacts.Add(exe);
            using (var resource = Resource("EzdMigrationBridge.exe"))
            using (var copy = File.Create(exe))
                resource.CopyTo(copy);
            StartMigrationBridge(exe, sdk);

            foreach (string file in files)
            {
                string prefix = templateKey(file);
                var mapping = mappings[prefix];
                var result = Data("file", Path.GetFileName(file), "mapping", mapping, "verified", false);
                results.Add(result);
                string inputCopy = Path.Combine(stage, results.Count + "-input.ezd");
                string outputCopy = Path.Combine(stage, results.Count + "-output.ezd");
                artifacts.Add(inputCopy);
                artifacts.Add(outputCopy);
                try
                {
                    VerifyTemplate(file, inputCopy, outputCopy, mapping, manifest.sampleText, result);
                    File.Copy(outputCopy, Path.Combine(output, Path.GetFileName(file)));
                    result["verified"] = true;
                    log("已迁移并验证  " + Path.GetFileName(file));
                }
                catch (Exception e)
                {
                    result["error"] = e.Message;
                    log(Path.GetFileName(file) + "  " + e.Message);
                    if (e is TimeoutException || bridge.HasExited) throw;
                }
            }
            if (results.All(item => (bool)item["verified"])) return 0;
            throw new IOException("部分模板未通过验证，详情见报告。");
        }
        catch (Exception e)
        {
            report["error"] = e.Message;
            log(e.Message);
            return 1;
        }
        finally
        {
            try
            {
                File.WriteAllText(Path.Combine(output, "verification.json"), json.Serialize(report), Utf8);
            }
            finally
            {
                StopBridge();
                foreach (string artifact in artifacts) File.Delete(artifact);
                if (Directory.Exists(stage)) Directory.Delete(stage);
            }
        }
    }

    private void VerifyTemplate(string file, string inputCopy, string outputCopy, Dictionary<string, string> mapping,
                                Dictionary<string, string> sample, Entity result)
    {
        string sourceHash = Hash(file);
        result["sourceSha256"] = sourceHash;
        File.Copy(file, inputCopy);
        Send("load", Data("templatePath", inputCopy));
        var before = Entities("migrationSnapshot");
        var after = RenameAndVerify(inputCopy, outputCopy, mapping, before);

        string outputHash = Hash(outputCopy);
        result["outputSha256"] = outputHash;
        if (sourceHash != Hash(file)) throw new IOException("原文件 SHA-256 发生变化");
        if (mapping.Count == 0 && sourceHash != outputHash) throw new IOException("静态模板副本与原件不一致");

        if (mapping.Count > 0)
        {
            var changes = mapping.Values.ToDictionary(name => name, name => sample[name], StringComparer.Ordinal);
            foreach (var change in changes) Send("change", Data("name", change.Key, "text", change.Value));
            var readback = Entities("entities");
            if (after.Length != readback.Length) throw new IOException("样例写入后对象数量发生变化");
            for (int i = 0; i < after.Length; i++)
            {
                string name = (string)after[i]["name"];
                string changedText;
                object expected = changes.TryGetValue(name, out changedText) ? changedText : after[i]["text"];
                if (!Equals(name, readback[i]["name"]) || !Equals(expected, readback[i]["text"]))
                    throw new IOException("样例写入读回不一致：" + name);
            }
            if (outputHash != Hash(outputCopy)) throw new IOException("样例写入影响了已保存的 EZD");
        }
        result["dynamicReadback"] = mapping.Values.OrderBy(name => name, StringComparer.Ordinal).ToArray();
        result["checked"] = new[] { "name", "order", "text", "bounds and Z", "pen", "SDK preview" };
        result["entities"] = after;
    }

    private Entity[] RenameAndVerify(string inputCopy, string outputCopy, Dictionary<string, string> mapping,
                                     Entity[] before)
    {
        object preview = Send("preview")["png"];
        var seen = new HashSet<string>(StringComparer.Ordinal);
        foreach (var entity in before)
            if (!seen.Add((string)entity["name"])) throw new IOException("对象重名：" + entity["name"]);

        foreach (var rename in mapping)
        {
            if (!seen.Contains(rename.Key)) throw new IOException("缺少对象：" + rename.Key);
            if (rename.Key == rename.Value) continue;
            if (!seen.Add(rename.Value)) throw new IOException("目标对象名称已存在：" + rename.Value);
            Send("migrationRename", Data("name", rename.Key, "newName", rename.Value));
        }
        if (mapping.Count == 0) File.Copy(inputCopy, outputCopy);
        else Send("migrationSave", Data("path", outputCopy));

        Send("load", Data("templatePath", outputCopy));
        var after = Entities("migrationSnapshot");
        if (before.Length != after.Length) throw new IOException("对象数量发生变化");
        for (int i = 0; i < before.Length; i++)
        {
            string oldName = (string)before[i]["name"];
            string newName;
            if (mapping.TryGetValue(oldName, out newName)) before[i]["name"] = newName;
            if (json.Serialize(before[i]) != json.Serialize(after[i]))
                throw new IOException("重载后对象不一致：" + oldName);
        }
        if (!Equals(preview, Send("preview")["png"])) throw new IOException("SDK 预览发生变化");
        return after;
    }

    private void StartMigrationBridge(string exe, string sdk)
    {
        bridge = Process.Start(new ProcessStartInfo
        {
            FileName = exe,
            WorkingDirectory = sdk,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            StandardOutputEncoding = Utf8
        });
        input = new StreamWriter(bridge.StandardInput.BaseStream, Utf8) { AutoFlush = true };
        Send("init", Data("sdkPath", sdk, "testMode", false, "initTimeoutMs", 33000));
    }

    private void StopBridge()
    {
        if (bridge == null) return;
        try
        {
            if (input != null) input.Dispose();
        }
        finally
        {
            try
            {
                if (!bridge.WaitForExit(2000)) { bridge.Kill(); bridge.WaitForExit(); }
            }
            finally { bridge.Dispose(); }
        }
    }

    private Entity Send(string command, Entity parameters = null)
    {
        int id = ++requestId;
        input.WriteLine(json.Serialize(Data("id", id, "cmd", command, "params", parameters ?? new Entity())));
        var elapsed = Stopwatch.StartNew();
        while (true)
        {
            var line = bridge.StandardOutput.ReadLineAsync();
            if (!line.Wait(Math.Max(0, 45000 - (int)elapsed.ElapsedMilliseconds)))
                throw new TimeoutException("迁移桥接程序响应超时：" + command);
            if (line.Result == null) throw new IOException("迁移桥接程序已退出：" + command);
            var response = json.Deserialize<Entity>(line.Result);
            if (response.ContainsKey("event"))
            {
                if (Equals(response["event"], "initDiagnostic"))
                    log((string)((Entity)response["data"])["message"]);
                continue;
            }
            if (!Equals(response["id"], id))
                throw new IOException("迁移桥接程序返回了不匹配的请求编号：" + command);
            if (!Equals(response["ok"], true))
            {
                var error = (Entity)response["error"];
                throw new IOException(command + "：" + error["message"]);
            }
            return (Entity)response["result"];
        }
    }

    private Entity[] Entities(string command)
    {
        return ((System.Collections.IEnumerable)Send(command)["entities"]).Cast<Entity>().ToArray();
    }

    private static string Prefix(string path)
    {
        return Path.GetFileName(path).Split('-')[0];
    }

    private static string RecipeKey(string path)
    {
        var match = Regex.Match(Path.GetFileNameWithoutExtension(path), @"^(R[1-4])-.+-(正面|侧面)$");
        return match.Success ? match.Groups[1].Value + "-" + match.Groups[2].Value : null;
    }

    private static bool MatchesSet(string[] files, Func<string, string> key,
                                   Dictionary<string, Dictionary<string, string>> mappings)
    {
        return files.Length == mappings.Count
            && new HashSet<string>(files.Select(key), StringComparer.Ordinal).SetEquals(mappings.Keys);
    }

    private static string Hash(string path)
    {
        using (var sha = SHA256.Create())
        using (var stream = File.OpenRead(path))
            return BitConverter.ToString(sha.ComputeHash(stream)).Replace("-", "");
    }

    private static Stream Resource(string name)
    {
        var resource = Assembly.GetExecutingAssembly().GetManifestResourceStream(name);
        if (resource == null) throw new IOException("迁移工具缺少内置资源：" + name);
        return resource;
    }

    private static Entity Data(params object[] entries)
    {
        var result = new Entity();
        for (int i = 0; i < entries.Length; i += 2) result.Add((string)entries[i], entries[i + 1]);
        return result;
    }

    private sealed class Manifest
    {
        public Dictionary<string, Dictionary<string, string>> mappingsByPrefix { get; set; }
        public Dictionary<string, Dictionary<string, string>> mappingsByRecipe { get; set; }
        public Dictionary<string, string> sampleText { get; set; }
    }
}
