using System;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;
using System.Diagnostics;
using System.Text;

namespace EzdOptimizer
{
    internal sealed class Sdk : IDisposable
    {
        public Sdk(string directory, Action<string> progress)
        {
            string mark = Path.Combine(directory, "MarkEzd.dll");
            string lmc = Path.Combine(directory, "Lmc1.dll");
            if (!File.Exists(mark) || !File.Exists(lmc) || !File.Exists(Path.Combine(directory, "EZCAD.CFG")))
                throw new IOException("请选择付费电脑上的完整 EZCAD2 SDK 文件夹，里面应有 MarkEzd.dll、Lmc1.dll 和 EZCAD.CFG。");

            progress("正在初始化已授权的 EZCAD2 SDK");
            Environment.CurrentDirectory = directory;
            if (!SetDllDirectory(directory) || LoadLibrary(mark) == IntPtr.Zero)
                throw new IOException("无法载入 32 位 MarkEzd.dll。Windows 错误码 " + Marshal.GetLastWin32Error() +
                    Environment.NewLine + mark);
            RequireLoadedFrom(mark);

            int status = lmc1_Initial2(directory, false);
            if (status != 0)
            {
                string message = status == 5
                    ? "SDK 初始化失败（错误码 5，Lmc1 版本不匹配）。请使用付费电脑原有的成套 SDK。"
                    : "已授权 SDK 初始化失败，错误码 " + status + "。请确认授权和控制卡就绪，并关闭正在占用 SDK 的程序。";
                throw new InvalidOperationException(message + Environment.NewLine +
                    Diagnostics(mark) + Environment.NewLine + Diagnostics(lmc));
            }

            try { RequireLoadedFrom(lmc); }
            catch { lmc1_Close(); throw; }
        }

        private static string LoadedPath(string name)
        {
            IntPtr module = GetModuleHandle(name);
            var actual = new StringBuilder(32768);
            return module != IntPtr.Zero && GetModuleFileName(module, actual, actual.Capacity) != 0
                ? actual.ToString() : null;
        }

        private static string Diagnostics(string selected)
        {
            string actual = LoadedPath(Path.GetFileName(selected));
            string versionPath = actual ?? selected;
            return Path.GetFileName(selected) + "  版本 " + FileVersionInfo.GetVersionInfo(versionPath).FileVersion +
                Environment.NewLine + (actual == null ? "所选文件 " + selected : "实际加载 " + actual);
        }

        private static void RequireLoadedFrom(string path)
        {
            if (!String.Equals(LoadedPath(Path.GetFileName(path)), path, StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException("SDK 模块并非来自所选文件夹。" + Environment.NewLine + Diagnostics(path));
        }

        public void Load(string path) { Check(lmc1_LoadEzdFile(path), "打开 EZD " + Path.GetFileName(path)); }
        public void Save(string path) { Check(lmc1_SaveEntLibToFile(path), "保存 EZD"); }
        public void MoveBefore(int from, int to) { Check(lmc1_MoveEntityBefore(from, to), "调整对象顺序"); }

        public void ReverseLine(Entity entity)
        {
            // RotateEnt accepts degrees. A half turn about the midpoint swaps
            // the endpoints without recreating the entity or changing its pen.
            Check(lmc1_RotateEnt(entity.Name, (entity.X0 + entity.X1) / 2,
                (entity.Y0 + entity.Y1) / 2, 180d), "反转扫描线 " + entity.Name);
        }

        public List<Entity> ReadEntities()
        {
            int count = lmc1_GetEntityCount();
            if (count <= 0)
                throw new InvalidDataException("EZD 没有可读取的对象。");
            var entities = new List<Entity>(count);
            var name = new StringBuilder(256);
            var content = new StringBuilder(32768);
            for (int index = 0; index < count; index++)
            {
                name.Clear();
                Check(lmc1_GetEntityName(index, name), "读取对象名称");
                var e = new Entity { Name = name.ToString(), Index = index };
                Check(lmc1_GetEntType(e.Name, out e.Type), "读取对象类型 " + e.Name);
                Check(lmc1_GetEntSize(e.Name, out e.X0, out e.Y0, out e.X1, out e.Y1, out e.Z),
                    "读取对象位置 " + e.Name);
                e.Pen = lmc1_GetPenNumberFromEnt(e.Name);
                if (e.Pen < 0 || e.Pen > 255)
                    throw new InvalidDataException("无效笔号。" + Environment.NewLine + e.Name);
                if (e.Type != 1)
                {
                    content.Clear();
                    if (lmc1_GetTextByName(e.Name, content) == 0)
                        e.Text = content.ToString();
                }
                entities.Add(e);
            }
            return entities;
        }

#if NATIVE_FILL
        public void ReplaceLogo(LogoContours logo, int remainingCount, int expectedIndex = -1)
        {
            int pen = logo.Lines[0].Pen;
            foreach (Entity line in logo.Lines)
                Check(lmc1_DeleteEnt(line.Name), "移除副本内旧 Logo 线段 " + line.Name);

            var names = new string[logo.Loops.Count];
            string prefix = "fill_" + Guid.NewGuid().ToString("N");
            for (int i = 0; i < names.Length; i++)
            {
                double[] points = logo.Loops[i];
                names[i] = prefix + "_" + i;
                Check(lmc1_AddCurveToLib(points, points.Length / 2, names[i], pen, 0), "创建闭合轮廓");
            }
            Check(lmc1_GroupEnt2(names, names.Length, logo.Name, pen), "合并 Logo 的闭合轮廓");
            Check(lmc1_HatchEnt(logo.Name, logo.Name), "创建原生填充对象");
            Check(lmc1_SetHatchEntParam2(logo.Name, false, 1, 1, false, pen, 1, true,
                false, false, 90d, logo.Pitch, 0d, 0d, 0d, 0d, logo.Pitch, 0, false, false, 0d, false, 1),
                "设置原生双向填充");
            List<Entity> current = ReadEntities();
            if (current.Count != remainingCount + 1)
                throw new InvalidDataException("SDK 没有把 Logo 合成一个顶层填充对象。");
            int currentIndex = current.FindIndex(e => e.Name == logo.Name);
            if (expectedIndex < 0) expectedIndex = logo.Lines[0].Index;
            if (currentIndex < expectedIndex)
                throw new InvalidDataException("SDK 返回的 Logo 对象顺序异常。");
            if (currentIndex != expectedIndex) MoveBefore(currentIndex, expectedIndex);
        }

        public void VerifyLogoHatch(LogoContours logo)
        {
            int contour, contourFirst, all, edge, average, loopReverse, autoRotation, cross;
            int enabled, pen, type, loop, cycles;
            double angle, spacing, edgeDist, startOffset, endOffset, reduction, loopDist, rotate;
            Check(lmc1_GetHatchEntParam2(logo.Name, out contour, 1, out enabled, out contourFirst,
                out pen, out type, out all, out edge, out average, out angle, out spacing,
                out edgeDist, out startOffset, out endOffset, out reduction, out loopDist,
                out loop, out loopReverse, out autoRotation, out rotate, out cross, out cycles),
                "读回 Logo 填充参数");
            if (contour != 0 || enabled == 0 || pen != logo.Lines[0].Pen || type != 1 || all == 0 ||
                edge != 0 || cross != 0 || cycles != 1 || Math.Abs(Math.Abs(angle % 180d) - 90d) > 0.0001 ||
                Math.Abs(spacing - logo.Pitch) > 0.00001)
                throw new InvalidDataException("SDK 重载后的 Logo 原生填充参数与设置不一致。");
        }

        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_DeleteEnt(string name);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_AddCurveToLib(double[] points, int count, string name, int pen, int hatch);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_GroupEnt2([MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr, SizeParamIndex = 1)] string[] names,
            int count, string group, int pen);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_HatchEnt(string entity, string hatch);
#endif

#if NATIVE_FILL || TEXT_FILL
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_SetHatchEntParam2(string name, bool contour, int index, int enabled,
            bool contourFirst, int pen, int type, bool all, bool edge, bool average, double angle,
            double spacing, double edgeDist, double startOffset, double endOffset, double reduction,
            double loopDist, int loop, bool loopReverse, bool autoRotation, double rotate, bool cross, int cycles);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_GetHatchEntParam2(string name, out int contour, int index, out int enabled,
            out int contourFirst, out int pen, out int type, out int all, out int edge, out int average,
            out double angle, out double spacing, out double edgeDist, out double startOffset, out double endOffset,
            out double reduction, out double loopDist, out int loop, out int loopReverse, out int autoRotation,
            out double rotate, out int cross, out int cycles);
#endif

#if TEXT_FILL
        public TextHatch ReadTextHatch(string name, int layer = 1)
        {
            TextHatch hatch;
            if (!TryReadTextHatch(name, layer, out hatch))
                throw new InvalidDataException("SDK 没有在此文字对象上找到填充记录。" + Environment.NewLine + name);
            return hatch;
        }

        public bool TryReadTextHatch(string name, int layer, out TextHatch h)
        {
            h = new TextHatch();
            int result = lmc1_GetHatchEntParam2(name, out h.Contour, layer, out h.Enabled, out h.ContourFirst,
                out h.Pen, out h.Type, out h.All, out h.Edge, out h.Average, out h.Angle, out h.Spacing,
                out h.EdgeDistance, out h.StartOffset, out h.EndOffset, out h.Reduction, out h.LoopDistance,
                out h.Loop, out h.LoopReverse, out h.AutoRotation, out h.Rotate, out h.Cross, out h.Cycles);
            // This SDK uses code 20 when a valid text entity has no hatch child.
            if (result == 20) return false;
            Check(result, "读取文字填充 " + name);
            return true;
        }

        public void WriteTextHatch(string name, TextHatch h, int layer = 1)
        {
            Check(lmc1_SetHatchEntParam2(name, h.Contour != 0, layer, h.Enabled, h.ContourFirst != 0,
                h.Pen, h.Type, h.All != 0, h.Edge != 0, h.Average != 0, h.Angle, h.Spacing,
                h.EdgeDistance, h.StartOffset, h.EndOffset, h.Reduction, h.LoopDistance,
                h.Loop, h.LoopReverse != 0, h.AutoRotation != 0, h.Rotate, h.Cross != 0, h.Cycles),
                "修改文字填充 " + name);
        }
#endif

#if BATCH_SIDE
        public PenProfile ReadPenProfile(int pen)
        {
            var result = new PenProfile();
            var name = new StringBuilder(256);
            Check(lmc1_GetPenParam4(pen, name, out result.Color, out result.Disabled, out result.Default,
                out result.Loops, out result.Speed, out result.Power, out result.Current, out result.Frequency,
                out result.PulseWidth, out result.On, out result.Off, out result.End, out result.Corner,
                out result.JumpSpeed, out result.MinJump, out result.MaxJump, out result.JumpLimit, out result.PointTime,
                out result.SpiContinuous, out result.SpiWave, out result.Yag, out result.PulseMode, out result.PulseCount,
                out result.Acceleration, out result.EndCompensation, out result.AccelerationDistance, out result.BreakAngle,
                out result.Wobble, out result.WobbleDiameter, out result.WobbleDistance), "读取笔号 " + pen);
            result.Name = name.ToString();
            return result;
        }

        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_GetPenParam4(int pen, StringBuilder name, out int color, out int disabled,
            out int useDefault, out int loops, out double speed, out double power, out double current, out int frequency,
            out double pulseWidth, out int on, out int off, out int end, out int corner, out double jumpSpeed,
            out int minJump, out int maxJump, out double jumpLimit, out double pointTime, out int spiContinuous,
            out int spiWave, out int yag, out int pulseMode, out int pulseCount, out int acceleration,
            out double endCompensation, out double accelerationDistance, out double breakAngle,
            out int wobble, out double wobbleDiameter, out double wobbleDistance);
#endif

        public void Dispose() { lmc1_Close(); }

        private static void Check(int result, string operation)
        {
            if (result != 0)
                throw new InvalidOperationException(operation + "失败，SDK 错误码 " + result + "。");
        }

        [DllImport("kernel32", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern bool SetDllDirectory(string path);
        [DllImport("kernel32", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern IntPtr LoadLibrary(string path);
        [DllImport("kernel32", CharSet = CharSet.Unicode)]
        private static extern IntPtr GetModuleHandle(string name);
        [DllImport("kernel32", CharSet = CharSet.Unicode)]
        private static extern uint GetModuleFileName(IntPtr module, StringBuilder path, int capacity);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_Initial2(string directory, [MarshalAs(UnmanagedType.Bool)] bool test);
        [DllImport("MarkEzd.dll", CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_Close();
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_LoadEzdFile(string path);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_SaveEntLibToFile(string path);
        [DllImport("MarkEzd.dll", CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_GetEntityCount();
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_GetEntityName(int index, StringBuilder name);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_GetEntType(string name, out short type);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_GetEntSize(string name, out double x0, out double y0,
            out double x1, out double y1, out double z);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_GetPenNumberFromEnt(string name);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_GetTextByName(string name, StringBuilder content);
        [DllImport("MarkEzd.dll", CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_MoveEntityBefore(int from, int to);
        [DllImport("MarkEzd.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
        private static extern int lmc1_RotateEnt(string name, double x, double y, double angle);
    }
}
