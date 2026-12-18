using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

namespace EzdOptimizer
{
    internal struct PenProfile
    {
        public string Name;
        public int Color, Disabled, Default, Loops, Frequency, On, Off, End, Corner, MinJump, MaxJump;
        public int SpiContinuous, SpiWave, Yag, PulseMode, PulseCount, Acceleration, Wobble;
        public double Speed, Power, Current, PulseWidth, JumpSpeed, JumpLimit, PointTime, EndCompensation;
        public double AccelerationDistance, BreakAngle, WobbleDiameter, WobbleDistance;
    }

    internal static class BatchSide
    {
        private static readonly Regex ScanName = new Regex(@"^(logo(?:_[0-9]+)?|picture_[0-9]+)_scan[1-9][0-9]*$",
            RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
        private static readonly Regex BarcodeName = new Regex(@"^(udiCode|barcode|gs1)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

        public static string Run(string source, string destination, string sdkPath,
            string snapshot, string stage, Action<string> progress)
        {
            string[] inputs = Directory.EnumerateFiles(source)
                .Where(p => Path.GetFileName(p).EndsWith("侧面.ezd", StringComparison.OrdinalIgnoreCase))
                .OrderBy(p => p, StringComparer.OrdinalIgnoreCase).ToArray();
            if (inputs.Length == 0)
                return "源文件夹中没有以 侧面.ezd 结尾的文件。未生成副本。";

            string staging = StageFolder(stage);
            var details = new List<string>();
            int successful = 0;
            try
            {
                Directory.CreateDirectory(staging);
                using (var sdk = new Sdk(sdkPath, progress))
                {
                    foreach (string file in inputs)
                    {
                        string name = Path.GetFileName(file);
                        progress("正在处理 " + name);
                        string work = Path.Combine(staging, ".file-work");
                        Directory.CreateDirectory(work);
                        try
                        {
                            string result = ProcessOne(sdk, file, snapshot, work);
                            string output = Path.Combine(work, name);
                            File.Move(output, Path.Combine(staging, name));
                            try
                            {
                                if (File.Exists(output + ".gs1.json"))
                                    File.Move(output + ".gs1.json", Path.Combine(staging, name + ".gs1.json"));
                            }
                            catch
                            {
                                File.Delete(Path.Combine(staging, name));
                                throw;
                            }
                            successful++;
                            details.Add(name + "　" + result);
                        }
                        catch (Exception ex)
                        {
                            if (!(ex is IOException || ex is InvalidDataException || ex is InvalidOperationException ||
                            ex is ArgumentException || ex is EntryPointNotFoundException || ex is OverflowException))
                                throw;
                            details.Add(name + "　未输出：" + ex.Message.Replace(Environment.NewLine, " "));
                        }
                        finally
                        {
                            NativeFill.DeleteStage(work);
                            File.Delete(snapshot);
                        }
                    }
                }

                string report = String.Join("\r\n", details);
                if (successful == 0)
                    return "没有文件通过核验。未生成副本。\r\n\r\n" + report;

                string folder = Path.Combine(destination, "侧面批量优化-" +
                    DateTime.Now.ToString("yyyyMMdd-HHmmss") + "-" + Guid.NewGuid().ToString("N").Substring(0, 8));
                File.WriteAllText(Path.Combine(staging, "优化报告.txt"), report, new UTF8Encoding(true));
                Directory.Move(staging, folder);
                return String.Format("已输出并核验\r\n{0}\r\n\r\n通过 {1}/{2} 份侧面文件。\r\n\r\n{3}",
                    folder, successful, inputs.Length, report);
            }
            finally
            {
                DeleteStage(staging);
                File.Delete(snapshot);
            }
        }

        private static string ProcessOne(Sdk sdk, string source, string snapshot, string working)
        {
            string sidecar = source + ".gs1.json";
            byte[] expression = File.Exists(sidecar) ? File.ReadAllBytes(sidecar) : null;
            var protectedNames = ReadExpressionNames(expression);
            byte[] hash = Optimizer.CopyAndHash(source, snapshot);
            string output = Path.Combine(working, Path.GetFileName(source));
            sdk.Load(snapshot);
            var before = sdk.ReadEntities();
            if (before.Select(e => e.Name).Distinct(StringComparer.OrdinalIgnoreCase).Count() != before.Count)
                throw new InvalidDataException("存在重名对象，无法逐项核验。");
            if (!protectedNames.All(name => before.Any(e => e.Name == name && e.Text != null)) ||
                before.Any(e => e.Name.StartsWith("udiCode", StringComparison.OrdinalIgnoreCase) && !protectedNames.Contains(e.Name)))
                throw new InvalidDataException("UDI 对象与配套 .ezd.gs1.json 的绑定不一致。");

            var logos = before.Select(e => ScanName.Match(e.Name)).Where(m => m.Success)
                .Select(m => m.Groups[1].Value).Distinct(StringComparer.OrdinalIgnoreCase)
                .Select(root =>
                {
                    Entity first = before.SingleOrDefault(e => e.Name.Equals(root, StringComparison.OrdinalIgnoreCase));
                    if (first == null) throw new InvalidDataException("缺少 Logo 的首个扫描对象 " + root);
                    return LogoContours.Rebuild(before, first.Name);
                }).OrderBy(l => l.Lines[0].Index).ToList();

            var penProfiles = before.Select(e => e.Pen).Distinct().ToDictionary(p => p, sdk.ReadPenProfile);
            var changed = DisableTextHatches(sdk, before, protectedNames);
            if (logos.Count == 0 && changed.Count == 0)
            {
                File.Copy(source, output);
                if (!hash.SequenceEqual(Optimizer.Hash(output)))
                    throw new IOException("原文件在复制时发生变化。");
                PublishSidecar(source, hash, sidecar, expression, output);
                return "未发现可优化的填充或 Logo 扫描线，已按原样复制。";
            }

            var expected = new List<Entity>(before);
            foreach (LogoContours logo in logos)
            {
                int index = expected.IndexOf(logo.Lines[0]);
                expected.RemoveRange(index + 1, logo.Lines.Count - 1);
                sdk.ReplaceLogo(logo, expected.Count - 1, index);
            }
            sdk.Save(output);
            sdk.Load(output);
            VerifyOutput(sdk, expected, logos, changed, penProfiles);
            PublishSidecar(source, hash, sidecar, expression, output);
            return String.Format("关闭 {0} 个文字对象的填充；{1} 段 Logo 扫描线替换为 {2} 个 Logo 对象。",
                changed.Count, logos.Sum(l => l.Lines.Count), logos.Count);
        }

        private static List<string> DisableTextHatches(Sdk sdk, List<Entity> entities, HashSet<string> protectedNames)
        {
            var changed = new List<string>();
            foreach (Entity entity in entities)
            {
                if (entity.Type != 2048 || entity.Text == null || protectedNames.Contains(entity.Name) ||
                    BarcodeName.IsMatch(entity.Name))
                    continue;
                bool modified = false;
                for (int layer = 1; layer <= 3; layer++)
                {
                    TextHatch hatch;
                    if (!sdk.TryReadTextHatch(entity.Name, layer, out hatch) || hatch.Enabled == 0)
                        continue;
                    hatch.Contour = 1;
                    hatch.Enabled = 0;
                    sdk.WriteTextHatch(entity.Name, hatch, layer);
                    modified = true;
                }
                if (modified) changed.Add(entity.Name);
            }
            return changed;
        }

        private static HashSet<string> ReadExpressionNames(byte[] expression)
        {
            var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            if (expression == null) return names;
            using (var reader = new StreamReader(new MemoryStream(expression), Encoding.UTF8, true))
            {
                var rules = new JavaScriptSerializer().Deserialize<Dictionary<string, Dictionary<string, object>>>(reader.ReadToEnd());
                if (rules == null) throw new InvalidDataException("配套表达式文件无效。");
                foreach (var rule in rules)
                {
                    object code;
                    if (rule.Value == null || !rule.Value.TryGetValue("expression", out code) ||
                        String.IsNullOrWhiteSpace(code as string) || !names.Add(rule.Key))
                        throw new InvalidDataException("配套表达式文件无效：" + rule.Key);
                }
            }
            return names;
        }

        private static void VerifyOutput(Sdk sdk, List<Entity> expected, List<LogoContours> logos,
            List<string> changed, Dictionary<int, PenProfile> penProfiles)
        {
            List<Entity> actual = sdk.ReadEntities();
            if (actual.Count != expected.Count)
                throw new InvalidDataException("重载后对象数量不一致。");
            var logoNames = new HashSet<string>(logos.Select(l => l.Name), StringComparer.Ordinal);
            foreach (LogoContours logo in logos)
            {
                int index = expected.IndexOf(logo.Lines[0]);
                Entity entity = actual[index];
                if (entity.Name != logo.Name || entity.Pen != logo.Lines[0].Pen ||
                    Math.Abs(entity.X0 - logo.Left) > logo.Pitch || Math.Abs(entity.X1 - logo.Right) > logo.Pitch ||
                    Math.Abs(entity.Y0 - logo.Bottom) > logo.Pitch || Math.Abs(entity.Y1 - logo.Top) > logo.Pitch)
                    throw new InvalidDataException("Logo 的位置、范围或笔号核验失败：" + logo.Name);
                sdk.VerifyLogoHatch(logo);
            }
            Optimizer.Verify(expected.Where(e => !logoNames.Contains(e.Name)).ToList(),
                actual.Where(e => !logoNames.Contains(e.Name)).ToList());
            foreach (string name in changed)
                for (int layer = 1; layer <= 3; layer++)
                {
                    TextHatch hatch;
                    if (sdk.TryReadTextHatch(name, layer, out hatch) &&
                        (hatch.Enabled != 0 || (layer == 1 && hatch.Contour == 0)))
                        throw new InvalidDataException("重载后文字填充或轮廓核验失败：" + name);
                }
            foreach (var pen in penProfiles)
                if (!sdk.ReadPenProfile(pen.Key).Equals(pen.Value))
                    throw new InvalidDataException("SDK 另存后笔号 " + pen.Key + " 的加工参数发生变化。");
        }

        private static void PublishSidecar(string source, byte[] hash, string sidecar, byte[] expression, string output)
        {
            if (!hash.SequenceEqual(Optimizer.Hash(source)) || File.Exists(sidecar) != (expression != null) ||
                (expression != null && !expression.SequenceEqual(File.ReadAllBytes(sidecar))))
                throw new IOException("原始 EZD 或配套表达式在处理期间发生变化。");
            if (expression != null) File.WriteAllBytes(output + ".gs1.json", expression);
        }

        public static string StageFolder(string stage) { return stage + ".staging"; }

        public static void DeleteStage(string folder)
        {
            if (!Directory.Exists(folder)) return;
            NativeFill.DeleteStage(Path.Combine(folder, ".file-work"));
            NativeFill.DeleteStage(folder);
        }
    }
}
