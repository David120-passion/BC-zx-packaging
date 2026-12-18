using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text.RegularExpressions;

namespace EzdOptimizer
{
    internal sealed class Entity
    {
        public string Name, Text;
        public short Type;
        public int Pen, Index;
        public double X0, Y0, X1, Y1, Z;
    }

    internal sealed class ScanLine
    {
        public Entity Entity;
        public double Row, Low, High;
    }

    internal sealed class Pass
    {
        public ScanLine Line;
        public bool Ascending;
    }

    internal sealed class ScanPlan
    {
        public List<Pass> Passes;
        public bool OriginalAscending;
        public int FirstIndex;
        public double Before, After;

        private const double Tolerance = 0.00001;
        private static readonly Regex ScanName = new Regex(
            @"^(?<root>logo(?:_[0-9]+)?|picture_[0-9]+)_scan(?<n>[1-9][0-9]*)$",
            RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

        public static IEnumerable<List<Entity>> FindGroups(List<Entity> entities)
        {
            var indexes = entities.ToDictionary(e => e.Name, StringComparer.OrdinalIgnoreCase);
            var numbered = entities.Select(e => new { Entity = e, Match = ScanName.Match(e.Name) })
                .Where(e => e.Match.Success);
            foreach (var group in numbered.GroupBy(e => e.Match.Groups["root"].Value, StringComparer.OrdinalIgnoreCase))
            {
                Entity first;
                if (!indexes.TryGetValue(group.Key, out first))
                    continue;
                var groupEntities = new[] { first }.Concat(group.Select(e => e.Entity))
                    .OrderBy(e => e.Index).ToList();
                if (groupEntities[0] != first || groupEntities.Count < 3)
                    continue;
                bool exporterOrder = true;
                for (int i = 1; i < groupEntities.Count; i++)
                {
                    if (groupEntities[i].Index != first.Index + i ||
                        !String.Equals(groupEntities[i].Name, first.Name + "_scan" + i, StringComparison.OrdinalIgnoreCase))
                    {
                        exporterOrder = false;
                        break;
                    }
                }
                if (exporterOrder)
                    yield return groupEntities;
            }
        }

        public static ScanPlan Create(List<Entity> entities)
        {
            Entity first = entities[0];
            bool vertical = first.X1 - first.X0 <= Tolerance;
            var rows = new List<List<ScanLine>>();
            foreach (Entity entity in entities)
            {
                double width = entity.X1 - entity.X0, height = entity.Y1 - entity.Y0;
                if (entity.Type != 1 || entity.Text != null || entity.Pen != first.Pen ||
                    Math.Abs(entity.Z - first.Z) > Tolerance ||
                    (vertical ? width > Tolerance || height <= Tolerance : height > Tolerance || width <= Tolerance))
                    return null;

                var line = new ScanLine
                {
                    Entity = entity,
                    Row = vertical ? (entity.X0 + entity.X1) / 2 : (entity.Y0 + entity.Y1) / 2,
                    Low = vertical ? entity.Y0 : entity.X0,
                    High = vertical ? entity.Y1 : entity.X1
                };
                if (rows.Count == 0 || Math.Abs(rows.Last()[0].Row - line.Row) > Tolerance)
                    rows.Add(new List<ScanLine>());
                rows.Last().Add(line);
            }
            if (rows.Count < 3)
                return null;

            // The exporter uses a 0.03 mm raster, with a slightly smaller interval
            // after dividing the image into an integer number of rows.
            double firstStep = rows[1][0].Row - rows[0][0].Row;
            if (Math.Abs(firstStep) < 0.025 || Math.Abs(firstStep) > 0.031)
                return null;
            for (int i = 2; i < rows.Count; i++)
            {
                double step = rows[i][0].Row - rows[i - 1][0].Row;
                double pitchCount = Math.Round(step / firstStep);
                if (pitchCount < 1 || Math.Abs(step - pitchCount * firstStep) > Tolerance)
                    return null;
            }

            // For these exporter-generated names, runs appear in their original
            // traversal order. Multiple runs on a row reveal the endpoint direction.
            bool? ascending = null;
            int directionEvidence = 0;
            foreach (var row in rows)
            {
                for (int i = 1; i < row.Count; i++)
                {
                    bool increasing = row[i - 1].High < row[i].Low - Tolerance;
                    bool decreasing = row[i].High < row[i - 1].Low - Tolerance;
                    if ((!increasing && !decreasing) || (ascending.HasValue && ascending.Value != increasing))
                        return null;
                    ascending = increasing;
                    directionEvidence++;
                }
            }
            if (directionEvidence < 3)
                return null;

            bool original = ascending.Value;
            double before = JumpLength(rows.SelectMany(r => r).Select(l => new Pass { Line = l, Ascending = original }));
            var forward = Snake(rows, original, original);
            var reverse = Snake(rows, !original, original);
            double forwardLength = JumpLength(forward), reverseLength = JumpLength(reverse);
            bool useForward = forwardLength <= reverseLength;
            double after = useForward ? forwardLength : reverseLength;
            if (before - after <= 0.01)
                return null;
            return new ScanPlan
            {
                Passes = useForward ? forward : reverse, OriginalAscending = original,
                FirstIndex = first.Index, Before = before, After = after
            };
        }

        private static List<Pass> Snake(List<List<ScanLine>> rows, bool ascending, bool original)
        {
            var passes = new List<Pass>();
            foreach (var row in rows)
            {
                IEnumerable<ScanLine> ordered = ascending == original ? row : row.AsEnumerable().Reverse();
                passes.AddRange(ordered.Select(l => new Pass { Line = l, Ascending = ascending }));
                ascending = !ascending;
            }
            return passes;
        }

        private static double JumpLength(IEnumerable<Pass> passes)
        {
            double total = 0;
            Pass previous = null;
            foreach (Pass pass in passes)
            {
                if (previous != null)
                {
                    double row = pass.Line.Row - previous.Line.Row;
                    double start = pass.Ascending ? pass.Line.Low : pass.Line.High;
                    double end = previous.Ascending ? previous.Line.High : previous.Line.Low;
                    double travel = start - end;
                    total += Math.Sqrt(row * row + travel * travel);
                }
                previous = pass;
            }
            return total;
        }
    }

    internal static class Optimizer
    {
        public static string Run(string source, string destination, string sdkPath, string snapshot, string stage, Action<string> progress)
        {
            try
            {
                var plans = new List<ScanPlan>();
                int skipped = 0;
                progress("正在制作原件的临时副本");
                byte[] sourceHash = CopyAndHash(source, snapshot);
                using (var sdk = new Sdk(sdkPath, progress))
                {
                    progress("正在读取原件的临时副本");
                    sdk.Load(snapshot);
                    List<Entity> before = sdk.ReadEntities();
                    if (before.Select(e => e.Name).Distinct(StringComparer.OrdinalIgnoreCase).Count() != before.Count)
                        return "此文件有重名对象，无法逐一核对，未生成副本。";

                    foreach (var group in ScanPlan.FindGroups(before))
                    {
                        ScanPlan plan = ScanPlan.Create(group);
                        if (plan == null) skipped++;
                        else plans.Add(plan);
                    }
                    if (plans.Count == 0)
                        return "未发现符合优化条件的原始扫描线组，未生成副本。";

                    progress("正在重排扫描线");
                    var expected = new List<Entity>(before);
                    foreach (ScanPlan plan in plans)
                    {
                        for (int offset = 0; offset < plan.Passes.Count; offset++)
                        {
                            Pass pass = plan.Passes[offset];
                            Entity entity = pass.Line.Entity;
                            int target = plan.FirstIndex + offset;
                            int from = expected.IndexOf(entity, target);
                            if (from < 0)
                                throw new InvalidDataException("未找到待重排对象。" + Environment.NewLine + entity.Name);
                            if (from != target)
                            {
                                sdk.MoveBefore(from, target);
                                expected.RemoveAt(from);
                                expected.Insert(target, entity);
                            }
                            if (pass.Ascending != plan.OriginalAscending)
                                sdk.ReverseLine(entity);
                        }
                    }

                    progress("正在保存并重新读取副本");
                    sdk.Save(stage);
                    sdk.Load(stage);
                    Verify(expected, sdk.ReadEntities());
                }

                if (!sourceHash.SequenceEqual(Hash(source)))
                    throw new IOException("原文件在优化期间发生变化，请重新选择后再试。");
                string targetPath = Publish(stage, destination, Path.GetFileNameWithoutExtension(source));
                double beforeTotal = plans.Sum(p => p.Before);
                double afterTotal = plans.Sum(p => p.After);
                string summary = String.Format(
                    "已输出并核验\r\n{0}\r\n\r\n优化 {1} 组，共 {2:N0} 段扫描线。\r\n" +
                    "组内空跳估算 {3:N1} → {4:N1} mm，减少 {5:P1}。\r\n" +
                    "空跳数据按扫描线几何估算，实际打标耗时以设备实测为准。",
                    targetPath, plans.Count, plans.Sum(p => p.Passes.Count), beforeTotal, afterTotal,
                    (beforeTotal - afterTotal) / beforeTotal);
                return skipped == 0 ? summary : summary + "\r\n另有 " + skipped + " 组未达到优化条件。";
            }
            finally
            {
                if (File.Exists(stage))
                    File.Delete(stage);
                if (File.Exists(snapshot))
                    File.Delete(snapshot);
            }
        }

        internal static byte[] CopyAndHash(string source, string snapshot)
        {
            // Keep the original open read-only while copying, and never hand its
            // path to the native SDK. CreateNew cannot overwrite an existing file.
            using (var original = new FileStream(source, FileMode.Open, FileAccess.Read, FileShare.Read))
            using (var copy = new FileStream(snapshot, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            using (var sha = SHA256.Create())
            {
                original.CopyTo(copy);
                original.Position = 0;
                return sha.ComputeHash(original);
            }
        }

        internal static byte[] Hash(string path)
        {
            using (var sha = SHA256.Create())
            using (var file = File.OpenRead(path))
                return sha.ComputeHash(file);
        }

        private static string Publish(string stage, string destination, string sourceName)
        {
            for (int i = 1; ; i++)
            {
                string suffix = i == 1 ? "" : "_" + i;
                string target = Path.Combine(destination, sourceName + "_走线优化" + suffix + ".ezd");
                try
                {
                    File.Move(stage, target);
                    return target;
                }
                catch (IOException)
                {
                    if (!File.Exists(target) || !File.Exists(stage)) throw;
                }
            }
        }

        internal static void Verify(List<Entity> expected, List<Entity> current)
        {
            if (expected.Count != current.Count)
                throw new InvalidDataException("核验失败，对象总数发生变化。");
            for (int i = 0; i < expected.Count; i++)
            {
                Entity a = expected[i], b = current[i];
                if (a.Name != b.Name || a.Text != b.Text || a.Type != b.Type || a.Pen != b.Pen ||
                    !Same(a.X0, b.X0) || !Same(a.Y0, b.Y0) || !Same(a.X1, b.X1) ||
                    !Same(a.Y1, b.Y1) || !Same(a.Z, b.Z))
                    throw new InvalidDataException("核验失败，对象顺序或属性发生变化。" + Environment.NewLine + a.Name);
            }
        }

        private static bool Same(double a, double b)
        {
            return Math.Abs(a - b) <= 0.00001;
        }
    }
}
