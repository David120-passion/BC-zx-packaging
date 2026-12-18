using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Web.Script.Serialization;

namespace EzdOptimizer
{
    internal struct TextHatch
    {
        // The shipped MarkEzd.dll writes these flags as four-byte values, including bit masks.
        public int Contour, ContourFirst, All, Edge, Average, LoopReverse, AutoRotation, Cross;
        public int Enabled, Pen, Type, Loop, Cycles;
        public double Angle, Spacing, EdgeDistance, StartOffset, EndOffset, Reduction, LoopDistance, Rotate;
    }

    internal static class TextFill
    {
        public static string Run(string source, string destination, string sdkPath, string snapshot,
            string stage, Action<string> progress)
        {
            string name = Path.GetFileName(source);
            if (!name.StartsWith("R2-", StringComparison.OrdinalIgnoreCase) ||
                !name.EndsWith("-侧面.ezd", StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException("此工具只处理 R2 侧面 EZD。");

            string sidecar = source + ".gs1.json";
            if (!File.Exists(sidecar))
                throw new FileNotFoundException("缺少同名 .ezd.gs1.json，无法核验 UDI 表达式。", sidecar);
            byte[] expression = File.ReadAllBytes(sidecar);
            Dictionary<string, Dictionary<string, object>> rules;
            using (var reader = new StreamReader(new MemoryStream(expression), Encoding.UTF8, true))
                rules = new JavaScriptSerializer().Deserialize<Dictionary<string, Dictionary<string, object>>>(reader.ReadToEnd());
            object code;
            if (rules == null || !rules.ContainsKey("udiCode") || rules["udiCode"] == null ||
                !rules["udiCode"].TryGetValue("expression", out code) || String.IsNullOrWhiteSpace(code as string))
                throw new InvalidDataException("配套表达式文件缺少有效的 udiCode。");

            string stagedFolder = StageFolder(stage);
            try
            {
                progress("正在复制原始 EZD");
                byte[] originalHash = Optimizer.CopyAndHash(source, snapshot);
                Directory.CreateDirectory(stagedFolder);
                string stagedEzd = Path.Combine(stagedFolder, name);
                var changed = new Dictionary<string, TextHatch>(StringComparer.Ordinal);
                int inspected = 0;
                using (var sdk = new Sdk(sdkPath, progress))
                {
                    sdk.Load(snapshot);
                    List<Entity> before = sdk.ReadEntities();
                    if (before.Select(e => e.Name).Distinct(StringComparer.OrdinalIgnoreCase).Count() != before.Count ||
                        !rules.Keys.All(rule => before.Any(e => e.Name == rule && e.Text != null)))
                        throw new InvalidDataException("对象名重复，或表达式找不到对应的 EZD 对象。");

                    var protectedNames = new HashSet<string>(rules.Keys, StringComparer.OrdinalIgnoreCase);
                    progress("正在读取并修改侧面文字填充");
                    foreach (Entity entity in before)
                    {
                        if (entity.Type != 2048 || entity.Text == null || protectedNames.Contains(entity.Name) ||
                            entity.Name.StartsWith("barcode", StringComparison.OrdinalIgnoreCase) ||
                            entity.Name.StartsWith("gs1", StringComparison.OrdinalIgnoreCase))
                            continue;
                        inspected++;
#if TEXT_CONTOUR
                        TextHatch original = sdk.ReadTextHatch(entity.Name);
                        bool modified = false;
                        for (int layer = 1; layer <= 3; layer++)
                        {
                            TextHatch hatch = layer == 1 ? original : sdk.ReadTextHatch(entity.Name, layer);
                            if (hatch.Enabled == 0)
                                continue;
                            hatch.Contour = 1;
                            hatch.Enabled = 0;
                            sdk.WriteTextHatch(entity.Name, hatch, layer);
                            modified = true;
                        }
                        if (modified)
                            changed.Add(entity.Name, original);
#else
                        TextHatch hatch = sdk.ReadTextHatch(entity.Name);
                        if (hatch.Enabled == 0 || Math.Abs(hatch.Spacing - 0.03) > 0.000001)
                            continue;
                        hatch.Spacing = 0.04;
                        sdk.WriteTextHatch(entity.Name, hatch);
                        changed.Add(entity.Name, hatch);
#endif
                    }

                    if (changed.Count == 0)
#if TEXT_CONTOUR
                        return inspected == 0
                            ? "SDK 没有识别到符合条件的普通文字对象。未生成副本。"
                            : "已读取 " + inspected + " 个普通文字对象，三层填充均关闭。未生成副本。";
#else
                        return "已读取 " + inspected + " 个普通文字对象，没有找到已启用 0.03 mm 填充的文字。未生成副本。";
#endif

                    sdk.Save(stagedEzd);
                    progress("正在重载并核对对象和填充参数");
                    sdk.Load(stagedEzd);
                    Optimizer.Verify(before, sdk.ReadEntities());
                    foreach (var item in changed)
                    {
#if TEXT_CONTOUR
                        for (int layer = 1; layer <= 3; layer++)
                        {
                            TextHatch actual = sdk.ReadTextHatch(item.Key, layer);
                            if (actual.Enabled != 0 || (layer == 1 && actual.Contour == 0))
                                throw new InvalidDataException("重载后仍有文字填充，或文字轮廓未保留。" +
                                    Environment.NewLine + item.Key);
                        }
#else
                        TextHatch actual = sdk.ReadTextHatch(item.Key);
                        if (Math.Abs(actual.Spacing - item.Value.Spacing) > 0.000001)
                            throw new InvalidDataException("重载后文字填充间距不符。" + Environment.NewLine + item.Key);
                        actual.Spacing = item.Value.Spacing;
                        if (!actual.Equals(item.Value))
                            throw new InvalidDataException("重载后其他文字填充参数发生变化。" + Environment.NewLine + item.Key);
#endif
                    }
                }

                if (!originalHash.SequenceEqual(Optimizer.Hash(source)) ||
                    !expression.SequenceEqual(File.ReadAllBytes(sidecar)))
                    throw new IOException("原始 EZD 或表达式在处理期间发生变化。");

                File.WriteAllBytes(stagedEzd + ".gs1.json", expression);
#if TEXT_CONTOUR
                const string folderPrefix = "R2-文字轮廓-";
                const string change = "{1} 个文字对象已关闭额外填充并保留轮廓。";
#else
                const string folderPrefix = "R2-文字填充040-";
                const string change = "{1} 个文字对象的填充间距已从 0.03 mm 调到 0.04 mm。";
#endif
                string folder = Path.Combine(destination, folderPrefix +
                    DateTime.Now.ToString("yyyyMMdd-HHmmss") + "-" + Guid.NewGuid().ToString("N").Substring(0, 8));
                Directory.Move(stagedFolder, folder);
                return String.Format(
                    "已输出并核验\r\n{0}\r\n\r\n" + change + "\r\n" +
                    "变量对象名和 UDI 表达式已核验。\r\n\r\n已调整：{2}",
                    Path.Combine(folder, name), changed.Count, String.Join("、", changed.Keys));
            }
            finally
            {
                DeleteStage(stagedFolder);
                File.Delete(snapshot);
            }
        }

        public static string StageFolder(string stage) { return stage + ".staging"; }

        public static void DeleteStage(string folder)
        {
            if (!Directory.Exists(folder)) return;
            foreach (string file in Directory.GetFiles(folder)) File.Delete(file);
            Directory.Delete(folder);
        }
    }
}
