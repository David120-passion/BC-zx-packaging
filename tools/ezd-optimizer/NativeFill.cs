using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

namespace EzdOptimizer
{
    internal sealed class LogoContours
    {
        private const double Units = 1000000d;

        public string Name;
        public List<Entity> Lines;
        public List<double[]> Loops;
        public double Pitch, Left, Right, Bottom, Top;

        public static LogoContours Rebuild(List<Entity> objects, string name = "logo")
        {
            var pattern = new Regex("^" + Regex.Escape(name) + @"(?:_scan[1-9][0-9]*)?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
            var lines = objects.Where(e => pattern.IsMatch(e.Name)).ToList();
            if (lines.Count < 100 || lines.Count > 5000 ||
                lines.Count(e => e.Name.Equals(name, StringComparison.OrdinalIgnoreCase)) != 1 ||
                lines.Last().Index - lines[0].Index + 1 != lines.Count ||
                lines.Any(e => e.Type != 1 || e.Text != null || e.Pen != lines[0].Pen ||
                    Math.Abs(e.Z) > 0.00001 || Math.Abs(e.X1 - e.X0) > 0.00001 || e.Y1 - e.Y0 < 0.00001))
                throw new InvalidDataException("未找到可核验的竖向 Logo 扫描线组。");

            var columns = lines.GroupBy(e => Grid((e.X0 + e.X1) / 2)).OrderBy(g => g.Key).ToList();
            if (columns.Count < 3)
                throw new InvalidDataException("Logo 扫描列不足。");
            double pitch = columns.Zip(columns.Skip(1), (a, b) => b.Key - a.Key).Min() / Units;
            double left = columns[0].Key / Units - pitch / 2;
            int width = 1 + (int)Math.Round((columns.Last().Key - columns[0].Key) / (pitch * Units));
            if (pitch < 0.025 || pitch > 0.031 || width > 1024)
                throw new InvalidDataException("Logo 扫描间距超出当前工具支持范围。");
            // Derive the pitch over the whole logo to avoid accumulating fixed
            // point rounding error while checking each original scan column.
            pitch = (columns.Last().Key - columns[0].Key) / Units / (width - 1);
            left = columns[0].Key / Units - pitch / 2;

            int[] ys = lines.SelectMany(e => new[] { Grid(e.Y0), Grid(e.Y1) }).Distinct().OrderBy(y => y).ToArray();
            if (ys.Length > 2048)
                throw new InvalidDataException("Logo 轮廓坐标过多。");
            var pixels = new bool[width, ys.Length - 1];
            foreach (var column in columns)
            {
                double offset = (column.Key - columns[0].Key) / Units;
                int x = (int)Math.Round(offset / pitch);
                if (Math.Abs(offset - x * pitch) > 0.00002 || x < 0 || x >= width)
                    throw new InvalidDataException("Logo 扫描列没有落在同一个规则网格上。");
                foreach (Entity line in column)
                {
                    int start = Array.BinarySearch(ys, Grid(line.Y0)), end = Array.BinarySearch(ys, Grid(line.Y1));
                    for (int y = start; y < end; y++)
                    {
                        if (pixels[x, y])
                            throw new InvalidDataException("Logo 有重叠的出光线段。");
                        pixels[x, y] = true;
                    }
                }
            }

            var loops = Trace(pixels);
            CheckCoverage(loops, pixels);
            return new LogoContours
            {
                Name = name, Lines = lines, Pitch = pitch, Left = left, Right = left + width * pitch,
                Bottom = ys[0] / Units, Top = ys.Last() / Units,
                Loops = loops.Select(loop => loop.SelectMany(p => new[] { left + p.X * pitch, ys[p.Y] / Units }).ToArray()).ToList()
            };
        }

        private static int Grid(double value)
        {
            return checked((int)Math.Round(value * Units));
        }

        // Edges run with the filled cell to their left. At a touching corner,
        // turn left first so diagonally adjacent islands stay separate.
        private static readonly Point[] Steps =
        {
            new Point(1, 0), new Point(0, 1), new Point(-1, 0), new Point(0, -1)
        };

        private static List<List<Point>> Trace(bool[,] pixels)
        {
            int width = pixels.GetLength(0), height = pixels.GetLength(1);
            var edges = new Dictionary<Point, int>();
            for (int x = 0; x < width; x++)
                for (int y = 0; y < height; y++)
                {
                    if (!pixels[x, y]) continue;
                    if (y == 0 || !pixels[x, y - 1]) Add(edges, new Point(x, y), 0);
                    if (x == width - 1 || !pixels[x + 1, y]) Add(edges, new Point(x + 1, y), 1);
                    if (y == height - 1 || !pixels[x, y + 1]) Add(edges, new Point(x + 1, y + 1), 2);
                    if (x == 0 || !pixels[x - 1, y]) Add(edges, new Point(x, y + 1), 3);
                }

            var loops = new List<List<Point>>();
            while (edges.Count > 0)
            {
                Point start = edges.First().Key, at = start;
                int next = Direction(edges[start], 0);
                var loop = new List<Point> { start };
                do
                {
                    int remaining = edges[at] & ~(1 << next);
                    if (remaining == 0) edges.Remove(at);
                    else edges[at] = remaining;
                    at = new Point(at.X + Steps[next].X, at.Y + Steps[next].Y);
                    if (at == start) break;
                    int mask;
                    if (!edges.TryGetValue(at, out mask))
                        throw new InvalidDataException("重建的 Logo 轮廓未闭合。");
                    int outgoing = Direction(mask, next);
                    if (outgoing != next) loop.Add(at);
                    next = outgoing;
                } while (true);
                loop.Add(start);
                if (loop.Count < 5)
                    throw new InvalidDataException("重建的 Logo 轮廓过短。");
                loops.Add(loop);
            }
            return loops;
        }

        private static void Add(Dictionary<Point, int> edges, Point at, int direction)
        {
            int mask;
            edges.TryGetValue(at, out mask);
            edges[at] = mask | (1 << direction);
        }

        private static int Direction(int mask, int incoming)
        {
            // Left, straight, right, back.
            foreach (int turn in new[] { 1, 0, 3, 2 })
            {
                int direction = (incoming + turn) % 4;
                if ((mask & (1 << direction)) != 0) return direction;
            }
            throw new InvalidDataException("重建的 Logo 轮廓方向无效。");
        }

        private static void CheckCoverage(List<List<Point>> loops, bool[,] expected)
        {
            int width = expected.GetLength(0), height = expected.GetLength(1);
            var crossings = new bool[width, height + 1];
            foreach (var loop in loops)
                for (int i = 1; i < loop.Count; i++)
                {
                    Point a = loop[i - 1], b = loop[i];
                    if (a.Y != b.Y) continue;
                    for (int x = Math.Min(a.X, b.X); x < Math.Max(a.X, b.X); x++)
                        crossings[x, a.Y] = !crossings[x, a.Y];
                }
            for (int x = 0; x < width; x++)
            {
                bool inside = false;
                for (int y = 0; y < height; y++)
                {
                    inside ^= crossings[x, y];
                    if (inside != expected[x, y])
                        throw new InvalidDataException("Logo 轮廓与原扫描线的出光覆盖不一致。");
                }
                if (inside != crossings[x, height])
                    throw new InvalidDataException("Logo 轮廓覆盖未闭合。");
            }
        }
    }

    internal static class NativeFill
    {
        public static string Run(string source, string destination, string sdkPath,
            string snapshot, string stage, Action<string> progress)
        {
            string name = Path.GetFileName(source);
            if (!name.StartsWith("R2-", StringComparison.OrdinalIgnoreCase) ||
                !name.EndsWith("-侧面.ezd", StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException("此版本仅支持 R2 侧面 EZD。");

            string sidecar = source + ".gs1.json";
            if (!File.Exists(sidecar))
                throw new FileNotFoundException("缺少与 EZD 同名的 .ezd.gs1.json，无法保留 UDI 表达式。", sidecar);
            byte[] expression = File.ReadAllBytes(sidecar);
            var rules = new JavaScriptSerializer().Deserialize<Dictionary<string, Dictionary<string, object>>>(
                File.ReadAllText(sidecar));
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
                int segments, outlines;
                using (var sdk = new Sdk(sdkPath, progress))
                {
                    sdk.Load(snapshot);
                    List<Entity> before = sdk.ReadEntities();
                    if (before.Select(e => e.Name).Distinct(StringComparer.OrdinalIgnoreCase).Count() != before.Count ||
                        !before.Any(e => e.Name == "udiCode" && e.Text != null))
                        throw new InvalidDataException("对象名重复或 EZD 中缺少 udiCode。");
                    progress("正在从原 Logo 扫描线重建闭合轮廓");
                    LogoContours logo = LogoContours.Rebuild(before);
                    segments = logo.Lines.Count;
                    outlines = logo.Loops.Count;
                    var replaced = new HashSet<string>(logo.Lines.Select(e => e.Name), StringComparer.OrdinalIgnoreCase);
                    var expected = before.Where(e => !replaced.Contains(e.Name)).ToList();
                    int index = logo.Lines[0].Index;

                    progress("正在创建 EZCAD2 原生填充对象");
                    sdk.ReplaceLogo(logo, expected.Count);
                    sdk.Save(stagedEzd);
                    progress("正在重载并核验填充、变量和 UDI");
                    sdk.Load(stagedEzd);
                    List<Entity> actual = sdk.ReadEntities();
                    if (actual.Count != expected.Count + 1 || actual[index].Name != "logo" ||
                        actual[index].Pen != logo.Lines[0].Pen ||
                        Math.Abs(actual[index].X0 - logo.Left) > logo.Pitch ||
                        Math.Abs(actual[index].X1 - logo.Right) > logo.Pitch ||
                        Math.Abs(actual[index].Y0 - logo.Bottom) > logo.Pitch ||
                        Math.Abs(actual[index].Y1 - logo.Top) > logo.Pitch)
                        throw new InvalidDataException("重载后 Logo 的对象位置、范围或笔号不符。");
                    sdk.VerifyLogoHatch(logo);
                    actual.RemoveAt(index);
                    Optimizer.Verify(expected, actual);
                }

                if (!originalHash.SequenceEqual(Optimizer.Hash(source)) ||
                    !expression.SequenceEqual(File.ReadAllBytes(sidecar)))
                    throw new IOException("原始 EZD 或配套表达式在处理期间发生变化。");

                File.WriteAllBytes(stagedEzd + ".gs1.json", expression);
                string folder = Path.Combine(destination, "R2-Logo原生填充-" +
                    DateTime.Now.ToString("yyyyMMdd-HHmmss") + "-" + Guid.NewGuid().ToString("N").Substring(0, 8));
                Directory.Move(stagedFolder, folder);
                return String.Format("已输出并核验\r\n{0}\r\n\r\nLogo 的 {1:N0} 个扫描线对象已替换为 1 个原生填充对象（{2:N0} 个闭合轮廓）。\r\n变量对象名和 UDI 表达式已核验。请用样件检查外观、扫码和实际耗时。",
                    Path.Combine(folder, name), segments, outlines);
            }
            finally
            {
                if (Directory.Exists(stagedFolder)) DeleteStage(stagedFolder);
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
