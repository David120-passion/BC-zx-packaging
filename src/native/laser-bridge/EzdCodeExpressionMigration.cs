using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;

using Entity = System.Collections.Generic.Dictionary<string, object>;

internal sealed partial class MigrationRunner
{
    public static int RunCodeExpressions(string source, string output, string sdk, Action<string> log)
    {
        return new MigrationRunner(log).ConvertCodeExpressions(source, output, sdk);
    }

    private int ConvertCodeExpressions(string source, string output, string sdk)
    {
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("输出目录已存在");
        string[] files = Directory.GetFiles(source, "*.ezd")
            .Where(file => String.Equals(Path.GetExtension(file), ".ezd", StringComparison.OrdinalIgnoreCase))
            .OrderBy(file => file, StringComparer.OrdinalIgnoreCase).ToArray();
        if (files.Length == 0) throw new IOException("原文件夹里没有 EZD 文件");

        string id = Guid.NewGuid().ToString("N");
        string stage = Path.Combine(Path.GetTempPath(), "iol-ezd-expressions-" + id);
        string publish = Path.Combine(Path.GetDirectoryName(output), ".ezd-expressions-" + id);
        var results = new List<Entity>();
        try
        {
            Directory.CreateDirectory(stage);
            Directory.CreateDirectory(publish);
            string exe = Path.Combine(stage, "EzdMigrationBridge.exe");
            using (var resource = Resource("EzdMigrationBridge.exe"))
            using (var copy = File.Create(exe))
                resource.CopyTo(copy);
            StartMigrationBridge(exe, sdk);

            foreach (string file in files)
            {
                string fileName = Path.GetFileName(file);
                string inputCopy = Path.Combine(stage, results.Count + "-input.ezd");
                string outputCopy = Path.Combine(stage, results.Count + "-output.ezd");
                string destination = Path.Combine(publish, fileName);
                string originalHash = Hash(file);
                File.Copy(file, inputCopy);
                Send("load", Data("templatePath", inputCopy));
                var before = Entities("migrationSnapshot");
                string sidecar = file + ".gs1.json";
                var rules = File.Exists(sidecar)
                    ? json.Deserialize<Entity>(File.ReadAllText(sidecar, Utf8)) : new Entity();
                if (rules == null) throw new IOException("表达式文件内容无效  " + sidecar);
                var mapping = BuildCodeExpressionMapping(before, rules);
                if (mapping.Count == 0) File.Copy(inputCopy, outputCopy);
                else RenameAndVerify(inputCopy, outputCopy, mapping, before);

                if (originalHash != Hash(file)) throw new IOException("原文件在转换期间发生变化  " + fileName);
                string outputHash = Hash(outputCopy);
                if (mapping.Count == 0 && originalHash != outputHash)
                    throw new IOException("直接复制的模板与原文件不一致  " + fileName);
                File.Copy(outputCopy, destination);
                if (rules.Count > 0)
                    File.WriteAllText(destination + ".gs1.json", json.Serialize(rules), Utf8);
                results.Add(Data("file", fileName, "renamed", mapping,
                    "sourceSha256", originalHash, "outputSha256", outputHash));
                log(fileName + "  已验证，改名 " + mapping.Count + " 个对象");
            }

            File.WriteAllText(Path.Combine(publish, "conversion-report.json"), json.Serialize(results), Utf8);
            Directory.Move(publish, output);
            return 0;
        }
        finally
        {
            try { StopBridge(); }
            finally
            {
                RemoveStagingFolder(stage);
                RemoveStagingFolder(publish);
            }
        }
    }

    private static Dictionary<string, string> BuildCodeExpressionMapping(Entity[] entities, Entity rules)
    {
        var names = new HashSet<string>(StringComparer.Ordinal);
        foreach (var entity in entities)
        {
            var name = (string)entity["name"];
            if (!names.Add(name)) throw new IOException("EZD 对象重名  " + name);
        }
        var reserved = new HashSet<string>(names, StringComparer.OrdinalIgnoreCase);
        reserved.UnionWith(rules.Keys);
        var mapping = new Dictionary<string, string>(StringComparer.Ordinal);
        int nextNumber = 1;
        foreach (var entity in entities)
        {
            var oldName = (string)entity["name"];
            if (oldName != "gs1_10__90" && oldName != "gs1_21__90") continue;
            if (entity["text"] == null) throw new IOException("EZD 条码对象无法更新  " + oldName);
            string newName;
            do
            {
                newName = nextNumber == 1 ? "udiCode" : "udiCode" + nextNumber;
                nextNumber++;
            } while (!reserved.Add(newName));
            mapping.Add(oldName, newName);

            object rule;
            if (!rules.TryGetValue(oldName, out rule))
            {
                string suffix = oldName == "gs1_10__90" ? "(10){{lotNo}}" : "(21){{serialNo}}";
                rule = Data("expression", "(01){{diNo}}(11){{productionDate}}(17){{expiryDate}}" + suffix,
                    "rotation", 90);
            }
            rules.Remove(oldName);
            rules.Add(newName, rule);
        }
        return mapping;
    }

    private static void RemoveStagingFolder(string path)
    {
        if (!Directory.Exists(path)) return;
        foreach (string file in Directory.GetFiles(path)) File.Delete(file);
        Directory.Delete(path);
    }
}
