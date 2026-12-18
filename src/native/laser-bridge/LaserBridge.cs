// LaserBridge - 32-bit Ezcad2 (MarkEzd.dll) JSON bridge process.
//
// Protocol: one JSON object per line on stdin (requests) / stdout (responses and events).
//   Request : {"id":1,"cmd":"init","params":{"sdkPath":"C:\\sdk","testMode":true}}
//   Request : {"id":1,"cmd":"design","params":{"design":{"name":"...","widthMm":100,"heightMm":60,
//             "pen":0,"objects":[{"kind":"text","name":"t1","text":"...","x":1,"y":2,"width":30,
//             "height":5,"rotation":0,"pen":0,"attributes":{...}},...]}}}
//   Response: {"id":1,"ok":true,"result":{...}}  or  {"id":1,"ok":false,"error":{"code":"...","message":"...","sdkCode":3}}
//   Event   : {"event":"markFinished","data":{"code":0}}
//
// Commands: ping, init, load, entities, change, replaceGs1, design, mark, redLight, stop, close.
// The process is compiled x86 so it can load the PE32 MarkEzd.dll; a 64-bit JVM
// cannot load that DLL directly, hence this bridge.
//
// Build (see build-laser-bridge.ps1):
//   C:\Windows\Microsoft.NET\Framework\v4.0.30319\csc.exe /platform:x86 /r:System.Web.Extensions.dll LaserBridge.cs
//
// SDK facts (verified against Ezcad2开发人员手册.chm and MarkEzdDll.h):
//   - TCHAR APIs: UNICODE build => wchar_t strings, cdecl calling convention.
//   - lmc1_Mark blocks until processing ends; lmc1_StopMark must run on another thread.
//   - Almost every function returns a common int error code (0 == success).

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace LaserBridge
{
    internal static class Ezd
    {
        public const int LMC1_ERR_SUCCESS = 0;
        public const int LMC1_ERR_EZCADRUN = 1;
        public const int LMC1_ERR_NOFINDCFGFILE = 2;
        public const int LMC1_ERR_FAILEDOPEN = 3;
        public const int LMC1_ERR_NODEVICE = 4;
        public const int LMC1_ERR_HARDVER = 5;
        public const int LMC1_ERR_DEVCFG = 6;
        public const int LMC1_ERR_STOPSIGNAL = 7;
        public const int LMC1_ERR_USERSTOP = 8;
        public const int LMC1_ERR_UNKNOW = 9;
        public const int LMC1_ERR_OUTTIME = 10;
        public const int LMC1_ERR_NOINITIAL = 11;
        public const int LMC1_ERR_READFILE = 12;
        public const int LMC1_ERR_OWENWNDNULL = 13;
        public const int LMC1_ERR_NOFINDFONT = 14;
        public const int LMC1_ERR_PENNO = 15;
        public const int LMC1_ERR_NOTTEXT = 16;
        public const int LMC1_ERR_SAVEFILE = 17;
        public const int LMC1_ERR_NOFINDENT = 18;
        public const int LMC1_ERR_STATUE = 19;
        public const int LMC1_ERR_PARAM = 20;
        public const int LMC1_ERR_DEVICE = 21;

        public static string Message(int code)
        {
            switch (code)
            {
                case LMC1_ERR_SUCCESS: return "success";
                case LMC1_ERR_EZCADRUN: return "EZCAD is already running";
                case LMC1_ERR_NOFINDCFGFILE: return "EZCAD.CFG not found";
                case LMC1_ERR_FAILEDOPEN: return "failed to open LMC1";
                case LMC1_ERR_NODEVICE: return "no valid lmc1 device";
                case LMC1_ERR_HARDVER: return "lmc1 version mismatch";
                case LMC1_ERR_DEVCFG: return "device configuration file not found";
                case LMC1_ERR_STOPSIGNAL: return "alarm signal";
                case LMC1_ERR_USERSTOP: return "stopped by user";
                case LMC1_ERR_UNKNOW: return "unknown error";
                case LMC1_ERR_OUTTIME: return "timeout";
                case LMC1_ERR_NOINITIAL: return "not initialized";
                case LMC1_ERR_READFILE: return "file read error";
                case LMC1_ERR_OWENWNDNULL: return "owner window is null";
                case LMC1_ERR_NOFINDFONT: return "font not found";
                case LMC1_ERR_PENNO: return "invalid pen number";
                case LMC1_ERR_NOTTEXT: return "entity is not a text object";
                case LMC1_ERR_SAVEFILE: return "failed to save file";
                case LMC1_ERR_NOFINDENT: return "entity not found";
                case LMC1_ERR_STATUE: return "operation not allowed in current state";
                case LMC1_ERR_PARAM: return "invalid parameter";
                case LMC1_ERR_DEVICE: return "hardware error";
                default: return "unrecognized error code " + code;
            }
        }

        [DllImport("kernel32", SetLastError = true, CharSet = CharSet.Unicode)]
        public static extern IntPtr LoadLibrary(string lpFileName);

        [DllImport("kernel32", CharSet = CharSet.Ansi, SetLastError = true)]
        public static extern IntPtr GetProcAddress(IntPtr hModule, string procName);

        [DllImport("kernel32", CharSet = CharSet.Unicode)]
        public static extern IntPtr GetModuleHandle(string moduleName);

        [DllImport("kernel32", CharSet = CharSet.Unicode)]
        public static extern uint GetModuleFileName(IntPtr module, StringBuilder path, int size);

        // Pre-load MarkEzd.dll by absolute path so the DllImport bindings below
        // resolve against the already-loaded module regardless of the working directory.
        // MarkEzd's DllMain locates EZCAD.CFG / FONT / PARAM relative to the process
        // current directory (verified empirically and per the manual: runtime files must
        // sit next to the host program), so the current directory must be the SDK path.
        public static IntPtr LoadSdk(string sdkPath)
        {
            string dllPath = Path.Combine(sdkPath, "MarkEzd.dll");
            IntPtr handle = LoadLibrary(dllPath);
            if (handle == IntPtr.Zero)
            {
                throw new InvalidOperationException("LoadLibrary failed for " + dllPath +
                    " (win32 error " + Marshal.GetLastWin32Error() + ")." +
                    " The SDK directory must contain the full Ezcad2 runtime (MarkEzd.dll," +
                    " EZCAD.CFG, FONT, PARAM) and the process working directory must be that directory.");
            }
            return handle;
        }

        public static T Bind<T>(IntPtr module, string name) where T : class
        {
            IntPtr p = GetProcAddress(module, name);
            if (p == IntPtr.Zero) return null;
            return Marshal.GetDelegateForFunctionPointer(p, typeof(T)) as T;
        }
    }

    // UNICODE TCHAR* -> LPWStr, cdecl (MSVC default).
    internal delegate int Lmc1Initial2([MarshalAs(UnmanagedType.LPWStr)] string strEzCadPath,
        [MarshalAs(UnmanagedType.Bool)] bool bTestMode);
    internal delegate int Lmc1Initial([MarshalAs(UnmanagedType.LPWStr)] string strEzCadPath,
        [MarshalAs(UnmanagedType.Bool)] bool bTestMode, IntPtr hOwenWnd);
    internal delegate int Lmc1Close();
    [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
    internal delegate IntPtr Lmc1GetPrevBitmap2(int width, int height);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
    internal delegate void Lmc1FreeBitmap(IntPtr bitmap);
    internal delegate int Lmc1LoadEzdFile([MarshalAs(UnmanagedType.LPWStr)] string strFileName);
    internal delegate int Lmc1GetEntityCount();
    internal delegate int Lmc1GetEntityName(int nEntityIndex,
        [MarshalAs(UnmanagedType.LPWStr)] StringBuilder szEntName);
    internal delegate int Lmc1GetTextByName([MarshalAs(UnmanagedType.LPWStr)] string strTextName,
        [MarshalAs(UnmanagedType.LPWStr)] StringBuilder strText);
    internal delegate int Lmc1ChangeTextByName([MarshalAs(UnmanagedType.LPWStr)] string strTextName,
        [MarshalAs(UnmanagedType.LPWStr)] string strTextNew);
    internal delegate int Lmc1Mark([MarshalAs(UnmanagedType.Bool)] bool bFlyMark);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
    internal delegate int Lmc1RedLightMark();
    internal delegate int Lmc1StopMark();
    internal delegate int Lmc1IsMarking();

    // Design (entity library) APIs, per MarkEzdDll.h: UNICODE TCHAR*, cdecl.
    // BOOL parameters marshal as 4-byte UnmanagedType.Bool; the C++ bool pair in
    // lmc1_SetTextEntParam4 marshals as 1-byte UnmanagedType.I1.
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1ClearEntLib();
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1AddTextToLib([MarshalAs(UnmanagedType.LPWStr)] string pStr,
        [MarshalAs(UnmanagedType.LPWStr)] string pEntName,
        double dPosX, double dPosY, double dPosZ, int nAlign, double dTextRotateAngle,
        int nPenNo, [MarshalAs(UnmanagedType.Bool)] bool bHatchText);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1SetTextEntParam4([MarshalAs(UnmanagedType.LPWStr)] string strTextName,
        [MarshalAs(UnmanagedType.LPWStr)] string strFontName,
        int nTextSpaceMode, double dTextSpace, double dCharHeight, double charWidthRatio,
        double dCharAngle, double dCharSpace, double dLineSpace, double spaceWidthRatio,
        int nTextAlign,
        [MarshalAs(UnmanagedType.I1)] bool bBold, [MarshalAs(UnmanagedType.I1)] bool bItalic);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1AddBarCodeToLib([MarshalAs(UnmanagedType.LPWStr)] string pStr,
        [MarshalAs(UnmanagedType.LPWStr)] string pEntName,
        double dPosX, double dPosY, double dPosZ, int nAlign, int nPenNo, int bHatchText,
        int nBarcodeType, [MarshalAs(UnmanagedType.U2)] ushort wBarCodeAttrib,
        double dHeight, double dNarrowWidth,
        [MarshalAs(UnmanagedType.LPArray, SizeConst = 4)] double[] dBarWidthScale,
        [MarshalAs(UnmanagedType.LPArray, SizeConst = 4)] double[] dSpaceWidthScale,
        double dMidCharSpaceScale,
        double dQuietLeftScale, double dQuietMidScale, double dQuietRightScale,
        double dQuietTopScale, double dQuietBottomScale,
        int nRow, int nCol, int nCheckLevel, int nSizeMode,
        double dTextHeight, double dTextWidth, double dTextOffsetX, double dTextOffsetY,
        double dTextSpace, double dDiameter,
        [MarshalAs(UnmanagedType.LPWStr)] string pTextFontName);
    // Flat contiguous (x1,y1,x2,y2,...) buffer; cdecl passes a pointer to the first
    // element, matching the header's double ptBuf[][2] (decayed to double*).
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1AddCurveToLib([MarshalAs(UnmanagedType.LPArray)] double[] ptBuf,
        int ptNum, [MarshalAs(UnmanagedType.LPWStr)] string pEntName,
        int nPenNo, int bHatch);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1AddFileToLib([MarshalAs(UnmanagedType.LPWStr)] string pFileName,
        [MarshalAs(UnmanagedType.LPWStr)] string pEntName,
        double dPosX, double dPosY, double dPosZ, int nAlign, double dRatio, int nPenNo,
        [MarshalAs(UnmanagedType.Bool)] bool bHatchFile);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1GetEntSize([MarshalAs(UnmanagedType.LPWStr)] string pEntName,
        out double dMinx, out double dMiny, out double dMaxx, out double dMaxy, out double dZ);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1ScaleEnt([MarshalAs(UnmanagedType.LPWStr)] string pEntName,
        double dCenx, double dCeny, double dScaleX, double dScaleY);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1MoveEnt([MarshalAs(UnmanagedType.LPWStr)] string pEntName,
        double dMovex, double dMovey);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1RotateEnt([MarshalAs(UnmanagedType.LPWStr)] string pEntName,
        double dCenx, double dCeny, double dAngle);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1GetHatchParam3([MarshalAs(UnmanagedType.I1)] ref bool bEnableContour,
        int nParamIndex, ref int bEnableHatch, ref int nPenNo, ref int nHatchType,
        [MarshalAs(UnmanagedType.I1)] ref bool bHatchAllCalc,
        [MarshalAs(UnmanagedType.I1)] ref bool bHatchEdge,
        [MarshalAs(UnmanagedType.I1)] ref bool bHatchAverageLine,
        ref double dHatchAngle, ref double dHatchLineDist, ref double dHatchEdgeDist,
        ref double dHatchStartOffset, ref double dHatchEndOffset, ref double dHatchLineReduction,
        ref double dHatchLoopDist, ref int nEdgeLoop,
        [MarshalAs(UnmanagedType.I1)] ref bool nHatchLoopRev,
        [MarshalAs(UnmanagedType.I1)] ref bool bHatchAutoRotate,
        ref double dHatchRotateAngle, [MarshalAs(UnmanagedType.I1)] ref bool bHatchCross);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1SetHatchParam3([MarshalAs(UnmanagedType.I1)] bool bEnableContour,
        int nParamIndex, int bEnableHatch, int nPenNo, int nHatchType,
        [MarshalAs(UnmanagedType.I1)] bool bHatchAllCalc,
        [MarshalAs(UnmanagedType.I1)] bool bHatchEdge,
        [MarshalAs(UnmanagedType.I1)] bool bHatchAverageLine,
        double dHatchAngle, double dHatchLineDist, double dHatchEdgeDist,
        double dHatchStartOffset, double dHatchEndOffset, double dHatchLineReduction,
        double dHatchLoopDist, int nEdgeLoop,
        [MarshalAs(UnmanagedType.I1)] bool nHatchLoopRev,
        [MarshalAs(UnmanagedType.I1)] bool bHatchAutoRotate,
        double dHatchRotateAngle, [MarshalAs(UnmanagedType.I1)] bool bHatchCross);

    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1SetHatchEntParam2([MarshalAs(UnmanagedType.LPWStr)] string name,
        bool contour, int index, int enabled, bool contourFirst, int pen, int type,
        bool all, bool edge, bool average, double angle, double spacing, double edgeDist,
        double startOffset, double endOffset, double reduction, double loopDist,
        int loop, bool loopReverse, bool autoRotation, double rotate, bool cross, int cycles);

    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1DeleteEnt([MarshalAs(UnmanagedType.LPWStr)] string name);

    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1GetPenNumberFromEnt([MarshalAs(UnmanagedType.LPWStr)] string name);

    [UnmanagedFunctionPointer(CallingConvention.Cdecl, CharSet = CharSet.Unicode)]
    internal delegate int Lmc1GetPenParam4(int pen, StringBuilder name,
        ref int color, ref bool disabled, ref bool useDefault, ref int loops,
        ref double speed, ref double power, ref double current, ref int frequency,
        ref double pulseWidth, ref int startDelay, ref int laserOffDelay,
        ref int endDelay, ref int polygonDelay, ref double jumpSpeed,
        ref int minJumpDelay, ref int maxJumpDelay, ref double jumpLimit, ref double pointTime,
        ref bool spiContinuous, ref int spiWave, ref int yagMode,
        ref bool pulsePointMode, ref int pulseCount, ref bool acceleration,
        ref double endCompensation, ref double accelerationDistance, ref double breakAngle,
        ref bool wobble, ref double wobbleDiameter, ref double wobbleDistance);

    internal sealed partial class Program
    {
        private static readonly JavaScriptSerializer Json = new JavaScriptSerializer();
        private static readonly object OutLock = new object();
        private static readonly object StateLock = new object();

        private static IntPtr s_module;
        private static bool s_initialized;
        private static bool s_closed;
        private static bool s_initHung;
        private static bool s_marking;
        private static int s_markGeneration;
        private static int[] s_designPens = new int[0];

        private static Lmc1Initial2 s_initial2;
        private static Lmc1Initial s_initial;
        private static Lmc1Close s_close;
        private static Lmc1LoadEzdFile s_loadEzd;
        private static Lmc1GetEntityCount s_getEntityCount;
        private static Lmc1GetEntityName s_getEntityName;
        private static Lmc1GetTextByName s_getTextByName;
        private static Lmc1ChangeTextByName s_changeTextByName;
        private static Lmc1Mark s_mark;
        private static Lmc1RedLightMark s_redLightMark;
        private static Lmc1StopMark s_stopMark;
        private static Lmc1ClearEntLib s_clearEntLib;
        private static Lmc1AddTextToLib s_addTextToLib;
        private static Lmc1SetTextEntParam4 s_setTextEntParam4;
        private static Lmc1AddBarCodeToLib s_addBarCodeToLib;
        private static Lmc1AddCurveToLib s_addCurveToLib;
        private static Lmc1AddFileToLib s_addFileToLib;
        private static Lmc1GetEntSize s_getEntSize;
        private static Lmc1ScaleEnt s_scaleEnt;
        private static Lmc1MoveEnt s_moveEnt;
        private static Lmc1RotateEnt s_rotateEnt;
        private static Lmc1GetHatchParam3 s_getHatchParam3;
        private static Lmc1SetHatchParam3 s_setHatchParam3;
        private static Lmc1SetHatchEntParam2 s_setHatchEntParam2;
        private static Lmc1GetPenParam4 s_getPenParam4;

        private static void WriteLine(string line)
        {
            lock (OutLock)
            {
                Console.Out.Write(line);
                Console.Out.Write('\n');
                Console.Out.Flush();
            }
        }

        private static void RespondOk(object id, Dictionary<string, object> result)
        {
            WriteLine(Json.Serialize(new Dictionary<string, object>
            {
                {"id", id}, {"ok", true}, {"result", result ?? new Dictionary<string, object>()}
            }));
        }

        private static void RespondError(object id, string code, string message, int? sdkCode)
        {
            var err = new Dictionary<string, object> {{"code", code}, {"message", message}};
            if (sdkCode.HasValue) err["sdkCode"] = sdkCode.Value;
            WriteLine(Json.Serialize(new Dictionary<string, object>
            {
                {"id", id}, {"ok", false}, {"error", err}
            }));
        }

        private static void EmitEvent(string name, Dictionary<string, object> data)
        {
            WriteLine(Json.Serialize(new Dictionary<string, object>
            {
                {"event", name}, {"data", data}
            }));
        }

        private static void InitDiagnostic(string message)
        {
            EmitEvent("initDiagnostic", new Dictionary<string, object> {{"message", message}});
        }

        private static string DescribeModule(string name, IntPtr module)
        {
            if (module == IntPtr.Zero) return name + " not loaded";
            var path = new StringBuilder(32768);
            uint length = Ezd.GetModuleFileName(module, path, path.Capacity);
            if (length == 0 || length >= path.Capacity) return name + " loaded, path unavailable";
            string filename = path.ToString();
            try
            {
                var version = FileVersionInfo.GetVersionInfo(filename);
                var file = new FileInfo(filename);
                return name + " loaded from " + filename + ", fileVersion=" +
                    (version.FileVersion ?? "unavailable") + ", productVersion=" +
                    (version.ProductVersion ?? "unavailable") + ", bytes=" + file.Length +
                    ", modifiedUtc=" + file.LastWriteTimeUtc.ToString("s", CultureInfo.InvariantCulture) + "Z";
            }
            catch (Exception ex)
            {
                return name + " loaded from " + filename + ", metadata unavailable: " + ex.Message;
            }
        }

        private static int Main()
        {
            Console.InputEncoding = Encoding.UTF8;
            Console.OutputEncoding = new UTF8Encoding(false); // UTF-8, no BOM
            Json.MaxJsonLength = 16 * 1024 * 1024;

            string line;
            while ((line = Console.In.ReadLine()) != null)
            {
                if (line.Length == 0) continue;
                Dictionary<string, object> request;
                try
                {
                    request = Json.Deserialize<Dictionary<string, object>>(line);
                }
                catch (Exception ex)
                {
                    RespondError(null, "BAD_REQUEST", "invalid JSON request: " + ex.Message, null);
                    continue;
                }
                object id = request.ContainsKey("id") ? request["id"] : null;
                string cmd = request.ContainsKey("cmd") ? request["cmd"] as string : null;
                var ps = request.ContainsKey("params") && request["params"] is Dictionary<string, object>
                    ? (Dictionary<string, object>)request["params"] : new Dictionary<string, object>();

                try
                {
                    Dispatch(id, cmd, ps);
                }
                catch (Exception ex)
                {
                    RespondError(id, "INTERNAL", ex.GetType().Name + ": " + ex.Message, null);
                }

                if (s_closed) break;
            }

            ShutdownSdk();
            return 0;
        }

        private static void Dispatch(object id, string cmd, Dictionary<string, object> ps)
        {
            switch (cmd == null ? "" : cmd)
            {
                case "ping":
                    RespondOk(id, new Dictionary<string, object>
                    {
                        {"pong", true},
                        {"arch", Environment.Is64BitProcess ? "x64" : "x86"},
                        {"initialized", s_initialized},
                        {"initHung", s_initHung}
                    });
                    return;
                case "init":
                    CmdInit(id, ps);
                    return;
#if EZD_MIGRATION
                case "migrationSnapshot":
                case "migrationRename":
                case "migrationSave":
                    DispatchMigration(id, cmd, ps);
                    return;
#endif
                case "load":
                    CmdLoad(id, ps);
                    return;
                case "entities":
                    CmdEntities(id);
                    return;
                case "change":
                    CmdChange(id, ps);
                    return;
                case "replaceGs1":
                    CmdReplaceGs1(id, ps);
                    return;
                case "design":
                    CmdDesign(id, ps);
                    return;
                case "preview":
                    CmdPreview(id);
                    return;
                case "mark":
                    CmdMark(id, ps);
                    return;
                case "redLight":
                    CmdRedLight(id);
                    return;
                case "stop":
                    CmdStop(id);
                    return;
                case "close":
                    CmdClose(id);
                    return;
                default:
                    RespondError(id, "UNKNOWN_COMMAND", "unknown command: " + cmd, null);
                    return;
            }
        }

        private static string GetString(Dictionary<string, object> ps, string key)
        {
            object v;
            if (!ps.TryGetValue(key, out v) || v == null) return null;
            return v as string;
        }

        private static bool GetBool(Dictionary<string, object> ps, string key, bool def)
        {
            object v;
            if (!ps.TryGetValue(key, out v) || v == null) return def;
            if (v is bool) return (bool)v;
            return def;
        }

        private static void CmdInit(object id, Dictionary<string, object> ps)
        {
            string sdkPath = GetString(ps, "sdkPath");
            bool testMode = GetBool(ps, "testMode", true);

            lock (StateLock)
            {
                if (s_initialized) { RespondError(id, "ALREADY_INITIALIZED", "SDK already initialized; close first", null); return; }
                if (s_initHung) { RespondError(id, "INIT_HUNG", "SDK initialization is stuck; only close is available", null); return; }
                if (s_closed) { RespondError(id, "CLOSED", "bridge already closed", null); return; }
            }
            if (string.IsNullOrWhiteSpace(sdkPath))
            {
                RespondError(id, "INVALID_PATH", "sdkPath is required", null);
                return;
            }
            if (!Directory.Exists(sdkPath))
            {
                RespondError(id, "INVALID_PATH", "sdkPath does not exist: " + sdkPath, null);
                return;
            }
            if (!File.Exists(Path.Combine(sdkPath, "MarkEzd.dll")))
            {
                RespondError(id, "INVALID_PATH", "MarkEzd.dll not found under sdkPath: " + sdkPath, null);
                return;
            }

            try
            {
                // The SDK DllMain resolves EZCAD.CFG/FONT/PARAM against the process
                // current directory, so force it before the DLL is mapped.
                Environment.CurrentDirectory = sdkPath;
                InitDiagnostic("LoadLibrary " + Path.Combine(sdkPath, "MarkEzd.dll"));
                s_module = Ezd.LoadSdk(sdkPath);
                InitDiagnostic(DescribeModule("MarkEzd.dll", s_module));
            }
            catch (Exception ex)
            {
                RespondError(id, "DLL_LOAD_FAILED", ex.Message, null);
                return;
            }

            s_initial2 = Ezd.Bind<Lmc1Initial2>(s_module, "lmc1_Initial2");
            s_initial = Ezd.Bind<Lmc1Initial>(s_module, "lmc1_Initial");
            InitDiagnostic("exports: lmc1_Initial2=" + (s_initial2 != null) +
                ", lmc1_Initial=" + (s_initial != null));
            s_close = Ezd.Bind<Lmc1Close>(s_module, "lmc1_Close");
            s_loadEzd = Ezd.Bind<Lmc1LoadEzdFile>(s_module, "lmc1_LoadEzdFile");
            s_getEntityCount = Ezd.Bind<Lmc1GetEntityCount>(s_module, "lmc1_GetEntityCount");
            s_getEntityName = Ezd.Bind<Lmc1GetEntityName>(s_module, "lmc1_GetEntityName");
            s_getTextByName = Ezd.Bind<Lmc1GetTextByName>(s_module, "lmc1_GetTextByName");
            s_changeTextByName = Ezd.Bind<Lmc1ChangeTextByName>(s_module, "lmc1_ChangeTextByName");
            s_mark = Ezd.Bind<Lmc1Mark>(s_module, "lmc1_Mark");
            s_redLightMark = Ezd.Bind<Lmc1RedLightMark>(s_module, "lmc1_RedLightMark");
            s_stopMark = Ezd.Bind<Lmc1StopMark>(s_module, "lmc1_StopMark");

            // Design (entity library) exports are bound best-effort: SDK builds that
            // predate them must not fail init for the classic commands; CmdDesign
            // reports DLL_BIND_FAILED itself when any is missing.
            s_clearEntLib = Ezd.Bind<Lmc1ClearEntLib>(s_module, "lmc1_ClearEntLib");
            s_addTextToLib = Ezd.Bind<Lmc1AddTextToLib>(s_module, "lmc1_AddTextToLib");
            s_setTextEntParam4 = Ezd.Bind<Lmc1SetTextEntParam4>(s_module, "lmc1_SetTextEntParam4");
            s_addBarCodeToLib = Ezd.Bind<Lmc1AddBarCodeToLib>(s_module, "lmc1_AddBarCodeToLib");
            s_addCurveToLib = Ezd.Bind<Lmc1AddCurveToLib>(s_module, "lmc1_AddCurveToLib");
            s_addFileToLib = Ezd.Bind<Lmc1AddFileToLib>(s_module, "lmc1_AddFileToLib");
            s_getEntSize = Ezd.Bind<Lmc1GetEntSize>(s_module, "lmc1_GetEntSize");
            s_scaleEnt = Ezd.Bind<Lmc1ScaleEnt>(s_module, "lmc1_ScaleEnt");
            s_moveEnt = Ezd.Bind<Lmc1MoveEnt>(s_module, "lmc1_MoveEnt");
            s_rotateEnt = Ezd.Bind<Lmc1RotateEnt>(s_module, "lmc1_RotateEnt");
            s_getHatchParam3 = Ezd.Bind<Lmc1GetHatchParam3>(s_module, "lmc1_GetHatchParam3");
            s_setHatchParam3 = Ezd.Bind<Lmc1SetHatchParam3>(s_module, "lmc1_SetHatchParam3");
            s_setHatchEntParam2 = Ezd.Bind<Lmc1SetHatchEntParam2>(s_module, "lmc1_SetHatchEntParam2");
            s_getPenParam4 = Ezd.Bind<Lmc1GetPenParam4>(s_module, "lmc1_GetPenParam4");

            if (s_close == null || s_loadEzd == null || s_getEntityCount == null ||
                s_getEntityName == null || s_getTextByName == null || s_changeTextByName == null ||
                s_mark == null || s_stopMark == null ||
                (s_initial == null && s_initial2 == null))
            {
                RespondError(id, "DLL_BIND_FAILED", "MarkEzd.dll is missing required exports", null);
                return;
            }

            // lmc1_Initial can block indefinitely when the LMC1 driver/card is absent
            // (observed on a driverless machine: the call never returns). Run it on a
            // dedicated thread and report a timeout instead of stalling the protocol;
            // after a hang the bridge stays alive only so the client can close/exit.
            int timeoutMs;
            {
                object tv;
                if (!ps.TryGetValue("initTimeoutMs", out tv) || tv == null) timeoutMs = 20000;
                else if (!int.TryParse(tv.ToString(), out timeoutMs) || timeoutMs <= 0) timeoutMs = 20000;
            }
            var gate = new ManualResetEventSlim(false);
            var result = new int?[1];
            var failure = new Exception[1];
            string entry = s_initial2 != null ? "lmc1_Initial2" : "lmc1_Initial";
            InitDiagnostic("calling " + entry + ", testMode=" + testMode + ", timeoutMs=" + timeoutMs);
            var elapsed = Stopwatch.StartNew();
            var initThread = new Thread(() =>
            {
                try
                {
                    result[0] = s_initial2 != null ? s_initial2(sdkPath, testMode) : s_initial(sdkPath, testMode, IntPtr.Zero);
                }
                catch (Exception ex)
                {
                    failure[0] = ex;
                }
                gate.Set();
            });
            initThread.IsBackground = true;
            initThread.Start();
            if (!gate.Wait(timeoutMs))
            {
                InitDiagnostic(entry + " still waiting after " + elapsed.ElapsedMilliseconds + " ms");
                lock (StateLock) { s_initHung = true; }
                s_close = null; // never call lmc1_Close on a failed initialization
                RespondError(id, "INIT_TIMEOUT",
                    "lmc1_Initial did not return within " + timeoutMs +
                    "ms; the LMC1 driver/board is most likely missing or not responding", null);
                return;
            }
            if (failure[0] != null)
            {
                RespondError(id, "SDK_ERROR", "lmc1_Initial raised " + failure[0].GetType().Name + ": " + failure[0].Message, null);
                return;
            }
            int rc = result[0].Value;
            InitDiagnostic(entry + " returned " + rc + " (" + Ezd.Message(rc) + ") after " +
                elapsed.ElapsedMilliseconds + " ms; " +
                DescribeModule("Lmc1.dll", Ezd.GetModuleHandle("Lmc1.dll")));
            if (rc != Ezd.LMC1_ERR_SUCCESS)
            {
                // Do not unload the SDK here: reload after unload breaks subsequent
                // LoadLibrary calls (win32 error 126). Keep the DLL mapped; a later
                // close/exit releases it.
                s_close = null; // never call lmc1_Close on a failed initialization
                RespondError(id, "SDK_ERROR", "lmc1_Initial failed: " + Ezd.Message(rc), rc);
                return;
            }

            lock (StateLock) { s_initialized = true; }
            RespondOk(id, new Dictionary<string, object>
            {
                {"initialized", true},
                {"testMode", testMode},
                {"sdkPath", sdkPath},
                {"usedInitial2", s_initial2 != null}
            });
        }

        private static void EnsureReady(object id, out bool ok)
        {
            ok = false;
            lock (StateLock)
            {
                if (s_closed) { RespondError(id, "CLOSED", "bridge already closed", null); return; }
                if (s_initHung) { RespondError(id, "INIT_HUNG", "SDK initialization is stuck; only close is available", null); return; }
                if (!s_initialized) { RespondError(id, "NOT_INITIALIZED", "SDK not initialized", null); return; }
                if (s_marking) { RespondError(id, "BUSY_MARKING", "marking in progress; stop before this operation", null); return; }
            }
            ok = true;
        }

        private static void CmdLoad(object id, Dictionary<string, object> ps)
        {
            bool ok;
            EnsureReady(id, out ok);
            if (!ok) return;

            string templatePath = GetString(ps, "templatePath");
            if (string.IsNullOrWhiteSpace(templatePath))
            {
                RespondError(id, "INVALID_PATH", "templatePath is required", null);
                return;
            }
            if (!File.Exists(templatePath))
            {
                RespondError(id, "INVALID_PATH", "template file does not exist: " + templatePath, null);
                return;
            }

            s_designPens = new int[0];
            int rc = s_loadEzd(templatePath);
            if (rc != Ezd.LMC1_ERR_SUCCESS)
            {
                RespondError(id, "SDK_ERROR", "lmc1_LoadEzdFile failed: " + Ezd.Message(rc), rc);
                return;
            }
            RespondOk(id, EnumerateEntities());
        }

        private static Dictionary<string, object> EnumerateEntities()
        {
            var entities = new List<object>();
            int count = s_getEntityCount();
            if (count < 0) throw new InvalidOperationException("lmc1_GetEntityCount returned " + count);
            for (int i = 0; i < count; i++)
            {
                var nameBuf = new StringBuilder(256);
                int rc = s_getEntityName(i, nameBuf);
                if (rc != Ezd.LMC1_ERR_SUCCESS)
                    throw new InvalidOperationException("lmc1_GetEntityName failed at index " + i + ": " + Ezd.Message(rc));
                string name = nameBuf.ToString();

                string text = null;
                var textBuf = new StringBuilder(32768);
                int trc = s_getTextByName(name, textBuf);
                if (trc == Ezd.LMC1_ERR_SUCCESS) text = textBuf.ToString();

                entities.Add(new Dictionary<string, object>
                {
                    {"name", name},
                    {"text", text},
                    {"order", i}
                });
            }
            return new Dictionary<string, object>
            {
                {"entities", entities},
                {"count", entities.Count}
            };
        }

        private static void CmdEntities(object id)
        {
            bool ok;
            EnsureReady(id, out ok);
            if (!ok) return;
            RespondOk(id, EnumerateEntities());
        }

        private static void CmdChange(object id, Dictionary<string, object> ps)
        {
            bool ok;
            EnsureReady(id, out ok);
            if (!ok) return;

            string name = GetString(ps, "name");
            string text = GetString(ps, "text");
            if (string.IsNullOrEmpty(name))
            {
                RespondError(id, "INVALID_PARAM", "name is required", null);
                return;
            }
            if (text == null)
            {
                RespondError(id, "INVALID_PARAM", "text is required", null);
                return;
            }

            int rc = s_changeTextByName(name, text);
            if (rc == Ezd.LMC1_ERR_NOFINDENT || rc == Ezd.LMC1_ERR_NOTTEXT)
            {
                RespondError(id, "ENTITY_NOT_FOUND", "text entity '" + name + "': " + Ezd.Message(rc), rc);
                return;
            }
            if (rc != Ezd.LMC1_ERR_SUCCESS)
            {
                RespondError(id, "SDK_ERROR", "lmc1_ChangeTextByName failed: " + Ezd.Message(rc), rc);
                return;
            }
            RespondOk(id, new Dictionary<string, object> {{"name", name}, {"text", text}});
        }

        private static void CmdReplaceGs1(object id, Dictionary<string, object> ps)
        {
            bool ready;
            EnsureReady(id, out ready);
            if (!ready) return;

            PlanObject matrix;
            try
            {
                string name = ReqString(ps, "name", "replaceGs1");
                if (String.IsNullOrWhiteSpace(name)) throw new DesignFormatException("name must not be empty");
                int size = ReqInt(ps, "matrixSize", "replaceGs1", 10, 144);
                matrix = new PlanObject
                {
                    Name = name,
                    RotationRad = -ReqNumber(ps, "rotationDegrees", "replaceGs1") * Math.PI / 180d,
                    MatrixSize = size,
                    MatrixRuns = ParseMatrixRuns(ps, size, "replaceGs1"),
                    MatrixHatchLineMm = ReadSideMatrixHatchLine()
                };
            }
            catch (DesignFormatException ex)
            {
                RespondError(id, "BAD_REQUEST", ex.Message, null);
                return;
            }

            var delete = Ezd.Bind<Lmc1DeleteEnt>(s_module, "lmc1_DeleteEnt");
            var getPen = Ezd.Bind<Lmc1GetPenNumberFromEnt>(s_module, "lmc1_GetPenNumberFromEnt");
            if (delete == null || getPen == null || s_getEntSize == null || s_addCurveToLib == null
                || s_getHatchParam3 == null || s_setHatchParam3 == null)
            {
                RespondError(id, "DLL_BIND_FAILED", "The SDK cannot replace a Data Matrix object", null);
                return;
            }

            double maxX, maxY, z;
            int rc = s_getEntSize(matrix.Name, out matrix.X, out matrix.Y, out maxX, out maxY, out z);
            if (rc != Ezd.LMC1_ERR_SUCCESS)
            {
                RespondError(id, "SDK_ERROR", "lmc1_GetEntSize failed: " + Ezd.Message(rc), rc);
                return;
            }
            matrix.Width = maxX - matrix.X;
            matrix.Height = maxY - matrix.Y;
            double side = Math.Min(matrix.Width, matrix.Height);
            if (Double.IsInfinity(side) || !(side / matrix.MatrixSize >= matrix.MatrixHatchLineMm * 2d))
            {
                RespondError(id, "INVALID_BOUNDS", "Data Matrix modules are too small for the hatch spacing", null);
                return;
            }
            matrix.Pen = getPen(matrix.Name);
            if (matrix.Pen < 0 || matrix.Pen > 255)
            {
                RespondError(id, "INVALID_PEN", "Cannot read the Data Matrix object's pen number", null);
                return;
            }

            var reserved = new HashSet<string>(StringComparer.Ordinal);
            for (int i = 1; i < matrix.MatrixRuns.Count; i++) reserved.Add(matrix.Name + "_v" + i);
            int entityCount = s_getEntityCount();
            for (int i = 0; i < entityCount; i++)
            {
                var name = new StringBuilder(256);
                rc = s_getEntityName(i, name);
                if (rc != Ezd.LMC1_ERR_SUCCESS || reserved.Contains(name.ToString()))
                {
                    RespondError(id, "ENTITY_CONFLICT", "Cannot reserve Data Matrix vector names", null);
                    return;
                }
            }
            rc = delete(matrix.Name);
            if (rc != Ezd.LMC1_ERR_SUCCESS)
            {
                RespondError(id, "SDK_ERROR", "lmc1_DeleteEnt failed: " + Ezd.Message(rc), rc);
                return;
            }
            string failedCall;
            rc = CreateVectorDataMatrix(matrix, out failedCall);
            if (rc != Ezd.LMC1_ERR_SUCCESS)
            {
                RespondError(id, "SDK_ERROR", failedCall + " failed: " + Ezd.Message(rc), rc);
                return;
            }
            RespondOk(id, new Dictionary<string, object> {{"name", matrix.Name}, {"runs", matrix.MatrixRuns.Count}});
        }

        // Raised while parsing params.design; converted to BAD_REQUEST by CmdDesign so
        // malformed input never surfaces as a NullReference/FormatException INTERNAL.
        private sealed class DesignFormatException : Exception
        {
            public DesignFormatException(string message) : base(message) { }
        }

        private const int BarcodeAttribHumanRead = 0x1000; // BARCODEATTRIB_HUMANREAD
        private const int DataMatrixBarcodeType = 17;
        private const double NaturalSizeEpsilon = 1e-9;

        private sealed class PlanObject
        {
            public bool FillText;
            public string Kind;
            public string Name;
            public string Text;
            public double X, Y, Width, Height;
            public double RotationRad;
            public int Pen;
            // text
            public string Font;
            public string FontFallback;
            public double FontHeight;
            public double FontScale;
            public double LetterSpacing;
            public int TextSpacingMode;
            public int Align;
            public bool Bold, Italic;
            // barcode
            public int BarcodeType;
            public bool DisplayText;
            public double Module;
            public int ErrorLevel;
            public int MatrixSize;
            public double MatrixHatchLineMm = 0.03d;
            public List<int[]> MatrixRuns;
            public bool HasVectorBounds;
            public double VectorMinX, VectorMinY, VectorMaxX, VectorMaxY;
            // curve
            public double[] Points;
            public bool Hatch;
            // image
            public string Source;
            public List<double[]> ImageScanLines;
            // shared rotation center (table sub-lines or whole-template transforms); otherwise use the object center.
            public bool HasRotCenter;
            public double RotCx, RotCy;
        }

        [DllImport("gdi32.dll")]
        private static extern uint GetObjectType(IntPtr handle);

        private static void CmdPreview(object id)
        {
            bool ok;
            EnsureReady(id, out ok);
            if (!ok) return;

            var getBitmap = Ezd.Bind<Lmc1GetPrevBitmap2>(s_module, "lmc1_GetPrevBitmap2");
            var freeBitmap = Ezd.Bind<Lmc1FreeBitmap>(s_module, "lmc1_FreeBitmap");
            if (getBitmap == null || freeBitmap == null)
            {
                RespondError(id, "PREVIEW_UNAVAILABLE", "当前 EZCAD SDK 不支持位图预览", null);
                return;
            }

            const uint gdiBitmapType = 7;
            IntPtr bitmap = getBitmap(1200, 1200);
            if (GetObjectType(bitmap) != gdiBitmapType)
            {
                RespondError(id, "PREVIEW_EMPTY", "EZCAD SDK 未返回有效的预览位图", null);
                return;
            }

            string png;
            try
            {
                using (var image = System.Drawing.Image.FromHbitmap(bitmap))
                using (var stream = new MemoryStream())
                {
                    image.Save(stream, System.Drawing.Imaging.ImageFormat.Png);
                    png = Convert.ToBase64String(stream.ToArray());
                }
            }
            finally
            {
                freeBitmap(bitmap);
            }
            RespondOk(id, new Dictionary<string, object> {{"png", png}});
        }

        private static void CmdDesign(object id, Dictionary<string, object> ps)
        {
            bool ok;
            EnsureReady(id, out ok);
            if (!ok) return;

            if (s_clearEntLib == null || s_addTextToLib == null || s_setTextEntParam4 == null ||
                s_addBarCodeToLib == null || s_addCurveToLib == null || s_addFileToLib == null ||
                s_getEntSize == null || s_scaleEnt == null || s_moveEnt == null || s_rotateEnt == null)
            {
                RespondError(id, "DLL_BIND_FAILED", "MarkEzd.dll is missing design (entity library) exports", null);
                return;
            }

            object designObj;
            if (!ps.TryGetValue("design", out designObj) || designObj == null)
            {
                RespondError(id, "BAD_REQUEST", "params.design is required", null);
                return;
            }

            List<PlanObject> plan;
            try
            {
                plan = ParseDesign(designObj);
            }
            catch (DesignFormatException ex)
            {
                RespondError(id, "BAD_REQUEST", ex.Message, null);
                return;
            }

            // The whole design is validated above, so a rejected request never leaves a
            // half-cleared entity library behind.
            s_designPens = new int[0];
            int rc = s_clearEntLib();
            if (rc != Ezd.LMC1_ERR_SUCCESS)
            {
                RespondError(id, "SDK_ERROR", "lmc1_ClearEntLib failed: " + Ezd.Message(rc), rc);
                return;
            }

            var bounds = new List<object>();
            foreach (PlanObject obj in plan)
            {
                string failedCall;
                rc = CreateObject(obj, out failedCall);
                if (rc != Ezd.LMC1_ERR_SUCCESS)
                {
                    // Abort immediately: no further objects, no mark; the SDK error code
                    // is reported verbatim so Java never sees a half-built design as ok.
                    RespondError(id, "SDK_ERROR", "design object '" + obj.Name + "': " +
                        failedCall + " failed: " + Ezd.Message(rc), rc);
                    return;
                }
                double minx, miny, maxx, maxy, z;
                if (obj.HasVectorBounds)
                {
                    minx = obj.VectorMinX; miny = obj.VectorMinY;
                    maxx = obj.VectorMaxX; maxy = obj.VectorMaxY;
                }
                else
                {
                    rc = s_getEntSize(obj.Name, out minx, out miny, out maxx, out maxy, out z);
                    if (rc != Ezd.LMC1_ERR_SUCCESS)
                    {
                        RespondError(id, "SDK_ERROR", "design object '" + obj.Name +
                            "': lmc1_GetEntSize failed: " + Ezd.Message(rc), rc);
                        return;
                    }
                }
                bounds.Add(new Dictionary<string, object>
                {
                    {"name", obj.Name}, {"minX", minx}, {"minY", miny},
                    {"maxX", maxx}, {"maxY", maxy}
                });
            }

            var pens = new HashSet<int>();
            foreach (PlanObject obj in plan) pens.Add(obj.Pen);
            s_designPens = new List<int>(pens).ToArray();
            RespondOk(id, new Dictionary<string, object> {{"created", plan.Count}, {"bounds", bounds}});
        }

        private static List<object> ReadObjectArray(object value, string what)
        {
            var enumerable = value as System.Collections.IEnumerable;
            if (enumerable == null || value is string || value is System.Collections.IDictionary)
                throw new DesignFormatException(what + " must be an array");
            var result = new List<object>();
            foreach (object item in enumerable)
            {
                result.Add(item);
            }
            return result;
        }

        private static List<PlanObject> ParseDesign(object designObj)
        {
            var design = designObj as Dictionary<string, object>;
            if (design == null) throw new DesignFormatException("params.design must be a JSON object");

            double? matrixSpacing = null;
            object rawProcess;
            if (design.TryGetValue("laserProcess", out rawProcess))
            {
                var process = rawProcess as Dictionary<string, object>;
                if (process == null) throw new DesignFormatException("design.laserProcess must be a JSON object");
                if (process.ContainsKey("matrixHatchLineMm"))
                {
                    double value = ReqNumber(process, "matrixHatchLineMm", "design.laserProcess");
                    if (value != 0.02d && value != 0.03d && value != 0.05d)
                        throw new DesignFormatException("design.laserProcess.matrixHatchLineMm must be 0.02, 0.03 or 0.05");
                    matrixSpacing = value;
                }
            }

            object objsObj;
            if (!design.TryGetValue("objects", out objsObj) || objsObj == null)
                throw new DesignFormatException("design.objects is required");
            var objs = ReadObjectArray(objsObj, "design.objects");
            if (objs.Count == 0) throw new DesignFormatException("design.objects must not be empty");

            double areaWidth = OptNumber(design, "widthMm", 100d);
            double areaHeight = OptNumber(design, "heightMm", 100d);
            if (areaWidth <= 0 || areaHeight <= 0)
                throw new DesignFormatException("design.widthMm/heightMm must be > 0");

            var plan = new List<PlanObject>(objs.Count);
            var names = new HashSet<string>(StringComparer.Ordinal);
            string designName = OptString(design, "name", "");
            bool lensSide = designName.EndsWith("_侧面", StringComparison.Ordinal)
                && (designName.StartsWith("GT-LS-HPL-0003_", StringComparison.Ordinal)
                    || designName.StartsWith("GT-LS-HPL-0012_", StringComparison.Ordinal)
                    || designName.StartsWith("GT-LS-HPL-0016_", StringComparison.Ordinal));
            for (int i = 0; i < objs.Count; i++)
            {
                string what = "design.objects[" + i + "]";
                var d = objs[i] as Dictionary<string, object>;
                if (d == null) throw new DesignFormatException(what + " must be a JSON object");
                var obj = ParseObject(d, what, names);
                obj.FillText = lensSide && obj.Kind == "text";
                if (obj.MatrixSize > 0)
                {
                    if (matrixSpacing.HasValue) obj.MatrixHatchLineMm = matrixSpacing.Value;
                    else if (lensSide && obj.Name == "barcode_1") obj.MatrixHatchLineMm = ReadSideMatrixHatchLine();
                }
                ConvertToSdkCoordinates(obj, areaWidth, areaHeight);
                // These three side templates use bitmap artwork for the 6.0 lens symbol.
                if (lensSide && obj.Kind == "image" &&
                    (designName.StartsWith("GT-LS-HPL-0003_", StringComparison.Ordinal)
                        ? obj.Name == "logo" : obj.Name == "picture_36"))
                {
                    PrepareLensIconScanLines(obj);
                }
                plan.Add(obj);
            }
            return plan;
        }

        private static double ReadSideMatrixHatchLine()
        {
            string setting = Environment.GetEnvironmentVariable("IOL_GS1_SIDE_HATCH_LINE_MM");
            switch (setting)
            {
                case null:
                case "":
                case "0.03": return 0.03d;
                case "0.02": return 0.02d;
                case "0.05": return 0.05d;
                default:
                    throw new DesignFormatException("IOL_GS1_SIDE_HATCH_LINE_MM must be 0.02, 0.03 or 0.05");
            }
        }

        private static void ConvertToSdkCoordinates(PlanObject o, double areaWidth, double areaHeight)
        {
            // The designer is top-left/Y-down; Ezcad is center-origin/Y-up.
            o.X -= areaWidth / 2d;
            o.Y = areaHeight / 2d - o.Y - o.Height;
            o.RotationRad = -o.RotationRad;
            if (o.Points != null)
            {
                for (int i = 0; i < o.Points.Length; i += 2)
                {
                    o.Points[i] -= areaWidth / 2d;
                    o.Points[i + 1] = areaHeight / 2d - o.Points[i + 1];
                }
            }
            if (o.HasRotCenter)
            {
                o.RotCx -= areaWidth / 2d;
                o.RotCy = areaHeight / 2d - o.RotCy;
            }
        }

        private static PlanObject ParseObject(Dictionary<string, object> d, string what,
            HashSet<string> names)
        {
            string kind = ReqString(d, "kind", what);
            string name = ReqString(d, "name", what);
            if (name.Length == 0) throw new DesignFormatException(what + ": name must not be empty");
            if (!names.Add(name)) throw new DesignFormatException(what + ": duplicate object name '" + name + "'");

            double x = ReqNumber(d, "x", what);
            double y = ReqNumber(d, "y", what);
            double width = ReqNumber(d, "width", what);
            double height = ReqNumber(d, "height", what);
            if (width < 0 || height < 0)
                throw new DesignFormatException(what + ": width/height must be >= 0");
            double rotationDeg = ReqNumber(d, "rotation", what);
            int pen = ReqInt(d, "pen", what, 0, 255);

            var attrs = GetAttributes(d, what);

            var o = new PlanObject
            {
                Kind = kind,
                Name = name,
                Text = "",
                X = x,
                Y = y,
                Width = width,
                Height = height,
                RotationRad = rotationDeg * Math.PI / 180d, // SDK angles are radians
                Pen = pen,
                Font = "Microsoft YaHei UI",
                FontScale = 1d,
                Align = 0,
                ErrorLevel = 1,
            };
            double cx, cy;
            if (OptNumber(attrs, "rotationCx", out cx) && OptNumber(attrs, "rotationCy", out cy))
            {
                o.HasRotCenter = true;
                o.RotCx = cx;
                o.RotCy = cy;
            }

            switch (kind)
            {
                case "text":
                    o.Text = ReqString(d, "text", what);
                    if (o.Text.Length == 0)
                        throw new DesignFormatException(what + ": text must not be empty");
                    string font = OptString(attrs, "font", null);
                    if (!string.IsNullOrWhiteSpace(font)) o.Font = font;
                    o.FontFallback = OptString(attrs, "fontFallback", null);
                    o.FontHeight = ReqPositiveNumber(attrs, "fontHeight", what + ".attributes");
                    o.FontScale = OptNumber(attrs, "fontScale", 1d);
                    if (o.FontScale <= 0)
                        throw new DesignFormatException(what + ".attributes.fontScale must be > 0");
                    o.LetterSpacing = OptNumber(attrs, "letterSpacing", 0d);
                    o.TextSpacingMode = OptInt(attrs, "textSpacingMode", 0, 2, 1, what + ".attributes");
                    o.Align = OptInt(attrs, "align", 0, 2, 0, what + ".attributes");
                    o.Bold = OptBool(attrs, "bold", false);
                    o.Italic = OptBool(attrs, "italic", false);
                    break;
                case "barcode":
                    o.Text = ReqString(d, "text", what);
                    if (o.Text.Length == 0)
                        throw new DesignFormatException(what + ": text (barcode content) must not be empty");
                    o.BarcodeType = ReqInt(attrs, "barcodeType", what + ".attributes", 0, 100);
                    o.Module = ReqPositiveNumber(attrs, "module", what + ".attributes");
                    o.DisplayText = OptBool(attrs, "displayText", false);
                    if (o.BarcodeType == DataMatrixBarcodeType)
                    {
                        o.MatrixSize = OptInt(attrs, "matrixSize", 0, 1024, 0, what + ".attributes");
                        if (o.MatrixSize > 0)
                        {
                            o.MatrixRuns = ParseMatrixRuns(attrs, o.MatrixSize, what + ".attributes");
                        }
                        o.Source = OptString(attrs, "matrixSource", null);
                        if (o.Source != null && !File.Exists(o.Source))
                            throw new DesignFormatException(what + ": attributes.matrixSource file does not exist");
                    }
                    o.ErrorLevel = OptInt(attrs, "errorLevel", 0, 8, 1, what + ".attributes");
                    break;
                case "curve":
                    o.Points = ParsePoints(attrs, what);
                    o.Hatch = OptBool(attrs, "hatch", false);
                    break;
                case "image":
                    o.Source = OptString(attrs, "source", null);
                    if (string.IsNullOrWhiteSpace(o.Source)) o.Source = OptString(d, "text", null);
                    if (string.IsNullOrWhiteSpace(o.Source))
                        throw new DesignFormatException(what + ": attributes.source (image file path) is required");
                    if (!File.Exists(o.Source))
                        throw new DesignFormatException(what + ": image file does not exist: " + o.Source);
                    break;
                default:
                    throw new DesignFormatException(what + ": unsupported kind '" + kind + "'");
            }

            return o;
        }

        private static int CreateObject(PlanObject o, out string failedCall)
        {
            int rc;
            switch (o.Kind)
            {
                case "text":
                    rc = s_addTextToLib(o.Text, o.Name, o.X, o.Y, 0d, 6, o.RotationRad, o.Pen, true);
                    if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_AddTextToLib"; return rc; }
                    bool asciiOnly = true;
                    foreach (char c in o.Text)
                    {
                        if (c > 0x7f) { asciiOnly = false; break; }
                    }
                    double textSpace = Math.Max(0.1, (asciiOnly ? 0.15 : 0.3) + o.LetterSpacing);
                    rc = SetTextFont(o, o.Font, textSpace);
                    if (rc == Ezd.LMC1_ERR_NOFINDFONT && !string.IsNullOrWhiteSpace(o.FontFallback)
                        && !string.Equals(o.Font, o.FontFallback, StringComparison.OrdinalIgnoreCase))
                    {
                        rc = SetTextFont(o, o.FontFallback, textSpace);
                    }
                    if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_SetTextEntParam4"; return rc; }
                    break;
                case "barcode":
                    if (o.MatrixSize > 0)
                    {
                        return CreateVectorDataMatrix(o, out failedCall);
                    }
                    if (o.Source != null)
                    {
                        // Import the encoded GS1 cells as a monochrome SDK bitmap.
                        rc = s_addFileToLib(o.Source, o.Name, o.X, o.Y, 0d, 6, 1d, o.Pen, false);
                        if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_AddFileToLib"; return rc; }
                        break;
                    }
                    ushort attrib = o.DisplayText ? (ushort)BarcodeAttribHumanRead : (ushort)0;
                    double humanTextHeight = o.DisplayText ? Math.Max(1d, o.Height / 5d) : 0d;
                    var unitScales = new[] { 1d, 1d, 1d, 1d };
                    rc = s_addBarCodeToLib(o.Text, o.Name, o.X, o.Y, 0d, 6, o.Pen, 0,
                        o.BarcodeType, attrib, o.Height, o.Module,
                        unitScales, unitScales, 1d, 1d, 1d, 1d, 1d, 1d,
                        0, 0, o.ErrorLevel, 0, humanTextHeight, 0d, 0d, 0d, 0d, 0d, "Microsoft YaHei");
                    if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_AddBarCodeToLib"; return rc; }
                    break;
                case "curve":
                    rc = s_addCurveToLib(o.Points, o.Points.Length / 2, o.Name, o.Pen, o.Hatch ? 1 : 0);
                    if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_AddCurveToLib"; return rc; }
                    break;
                case "image":
                    if (o.ImageScanLines != null)
                        return CreateLensIconScanLines(o, out failedCall);
                    rc = s_addFileToLib(o.Source, o.Name, o.X, o.Y, 0d, 6, 1d, o.Pen, false);
                    if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_AddFileToLib"; return rc; }
                    break;
                default:
                    failedCall = "design";
                    return Ezd.LMC1_ERR_PARAM;
            }
            rc = Calibrate(o, out failedCall);
            if (rc != Ezd.LMC1_ERR_SUCCESS || !o.FillText) return rc;

            // Fill the calibrated text in place so the spacing is in device millimeters.
            if (s_setHatchEntParam2 == null)
            {
                failedCall = "lmc1_SetHatchEntParam2 binding";
                return Ezd.LMC1_ERR_UNKNOW;
            }
            failedCall = "lmc1_SetHatchEntParam2";
            return s_setHatchEntParam2(o.Name, true, 1, 1, false, o.Pen, 1, false, false, false,
                0d, 0.03d, 0d, 0d, 0d, 0d, 0.03d, 0, false, false, 0d, false, 1);
        }

        private static void PrepareLensIconScanLines(PlanObject o)
        {
            const double lineSpacingMm = 0.03d;
            double rowCount = Math.Ceiling(o.Height / lineSpacingMm);
            if (o.Width <= 0 || rowCount < 1 || rowCount > 4096)
                throw new DesignFormatException("Invalid lens icon size: " + o.Name);

            o.ImageScanLines = new List<double[]>();
            double cx = o.HasRotCenter ? o.RotCx : o.X + o.Width / 2d;
            double cy = o.HasRotCenter ? o.RotCy : o.Y + o.Height / 2d;
            double cos = Math.Cos(o.RotationRad), sin = Math.Sin(o.RotationRad);
            double minX = double.MaxValue, minY = double.MaxValue;
            double maxX = double.MinValue, maxY = double.MinValue;

            try
            {
                using (var image = new System.Drawing.Bitmap(o.Source))
                {
                    int rows = (int)rowCount;
                    for (int row = 0; row < rows; row++)
                    {
                        double fraction = (row + 0.5d) / rows;
                        int pixelY = (int)(fraction * image.Height);
                        double dy = o.Y + o.Height * (1d - fraction) - cy;
                        int start = -1;
                        for (int x = 0; x <= image.Width; x++)
                        {
                            bool dark = false;
                            if (x < image.Width)
                            {
                                var pixel = image.GetPixel(x, pixelY);
                                // Threshold grayscale after compositing transparent pixels on white.
                                dark = pixel.A * (765 - pixel.R - pixel.G - pixel.B) >= 255 * 384;
                            }
                            if (dark)
                            {
                                if (start < 0) start = x;
                                continue;
                            }
                            if (start < 0) continue;

                            double left = o.X + o.Width * start / image.Width - cx;
                            double right = o.X + o.Width * x / image.Width - cx;
                            double x1 = cx + left * cos - dy * sin, y1 = cy + left * sin + dy * cos;
                            double x2 = cx + right * cos - dy * sin, y2 = cy + right * sin + dy * cos;
                            o.ImageScanLines.Add(new[] {x1, y1, x2, y2});
                            minX = Math.Min(minX, Math.Min(x1, x2));
                            minY = Math.Min(minY, Math.Min(y1, y2));
                            maxX = Math.Max(maxX, Math.Max(x1, x2));
                            maxY = Math.Max(maxY, Math.Max(y1, y2));
                            start = -1;
                        }
                    }
                }
            }
            catch (ArgumentException ex)
            {
                throw new DesignFormatException("Cannot read lens icon '" + o.Name + "': " + ex.Message);
            }
            if (o.ImageScanLines.Count == 0)
                throw new DesignFormatException("Lens icon contains no dark pixels: " + o.Name);
            o.VectorMinX = minX; o.VectorMinY = minY;
            o.VectorMaxX = maxX; o.VectorMaxY = maxY;
            o.HasVectorBounds = true;
        }

        private static int CreateLensIconScanLines(PlanObject o, out string failedCall)
        {
            for (int i = 0; i < o.ImageScanLines.Count; i++)
            {
                string name = i == 0 ? o.Name : o.Name + "_scan" + i;
                int rc = s_addCurveToLib(o.ImageScanLines[i], 2, name, o.Pen, 0);
                if (rc != Ezd.LMC1_ERR_SUCCESS)
                {
                    failedCall = "lmc1_AddCurveToLib(" + name + ")";
                    return rc;
                }
            }
            failedCall = null;
            return Ezd.LMC1_ERR_SUCCESS;
        }

        private static List<int[]> ParseMatrixRuns(Dictionary<string, object> data, int size, string what)
        {
            object runsObj;
            if (!data.TryGetValue("matrixRuns", out runsObj))
                throw new DesignFormatException(what + ".matrixRuns is required");
            var runs = new List<int[]>();
            foreach (object item in ReadObjectArray(runsObj, what + ".matrixRuns"))
            {
                var run = item as Dictionary<string, object>;
                if (run == null) throw new DesignFormatException(what + ": matrix run must be an object");
                int x = ReqInt(run, "x", what + ".matrixRun", 0, size - 1);
                int y = ReqInt(run, "y", what + ".matrixRun", 0, size - 1);
                int width = ReqInt(run, "width", what + ".matrixRun", 1, size);
                if (x + width > size) throw new DesignFormatException(what + ": matrix run exceeds matrixSize");
                runs.Add(new[] {x, y, width});
            }
            if (runs.Count == 0) throw new DesignFormatException(what + ".matrixRuns must not be empty");
            return runs;
        }

        private static int CreateVectorDataMatrix(PlanObject o, out string failedCall)
        {
            if (s_getHatchParam3 == null || s_setHatchParam3 == null)
            {
                failedCall = "lmc1_GetHatchParam3/lmc1_SetHatchParam3 binding";
                return Ezd.LMC1_ERR_UNKNOW;
            }
            var original = new HatchState();
            int rc = original.Capture();
            if (rc != Ezd.LMC1_ERR_SUCCESS)
            {
                failedCall = "lmc1_GetHatchParam3";
                return rc;
            }
            int result;
            int restoreResult;
            try
            {
                result = original.UseDenseMatrixHatch(o.Pen, o.MatrixHatchLineMm);
                failedCall = "lmc1_SetHatchParam3";
                if (result == Ezd.LMC1_ERR_SUCCESS)
                    result = CreateVectorDataMatrixCurves(o, out failedCall);
            }
            finally
            {
                restoreResult = original.Restore();
            }
            if (restoreResult != Ezd.LMC1_ERR_SUCCESS)
            {
                failedCall = "lmc1_SetHatchParam3 restore";
                return restoreResult;
            }
            return result;
        }

        private static int CreateVectorDataMatrixCurves(PlanObject o, out string failedCall)
        {
            double targetCenterX = o.X + o.Width / 2d, targetCenterY = o.Y + o.Height / 2d;
            double side = Math.Min(o.Width, o.Height);
            double targetX = targetCenterX - side / 2d, targetY = targetCenterY - side / 2d;
            double rotationCx = o.HasRotCenter ? o.RotCx : targetCenterX;
            double rotationCy = o.HasRotCenter ? o.RotCy : targetCenterY;
            double cos = Math.Cos(o.RotationRad), sin = Math.Sin(o.RotationRad);
            double minX = double.MaxValue, minY = double.MaxValue;
            double maxX = double.MinValue, maxY = double.MinValue;

            for (int i = 0; i < o.MatrixRuns.Count; i++)
            {
                int[] run = o.MatrixRuns[i];
                double left = targetX + side * run[0] / o.MatrixSize;
                double right = targetX + side * (run[0] + run[2]) / o.MatrixSize;
                double bottom = targetY + side * (o.MatrixSize - run[1] - 1) / o.MatrixSize;
                double top = targetY + side * (o.MatrixSize - run[1]) / o.MatrixSize;
                double[] xs = {left, right, right, left, left};
                double[] ys = {bottom, bottom, top, top, bottom};
                var points = new double[10];
                for (int p = 0; p < 5; p++)
                {
                    double dx = xs[p] - rotationCx, dy = ys[p] - rotationCy;
                    double x = rotationCx + dx * cos - dy * sin;
                    double y = rotationCy + dx * sin + dy * cos;
                    points[p * 2] = x; points[p * 2 + 1] = y;
                    minX = Math.Min(minX, x); minY = Math.Min(minY, y);
                    maxX = Math.Max(maxX, x); maxY = Math.Max(maxY, y);
                }
                string name = i == 0 ? o.Name : o.Name + "_v" + i;
                int rc = s_addCurveToLib(points, 5, name, o.Pen, 1);
                if (rc != Ezd.LMC1_ERR_SUCCESS)
                {
                    failedCall = "lmc1_AddCurveToLib(" + name + ")";
                    return rc;
                }
            }
            o.VectorMinX = minX; o.VectorMinY = minY;
            o.VectorMaxX = maxX; o.VectorMaxY = maxY;
            o.HasVectorBounds = true;
            failedCall = null;
            return Ezd.LMC1_ERR_SUCCESS;
        }

        private sealed class HatchState
        {
            private bool contour, allCalc, edge, averageLine, loopRev, autoRotate, cross;
            private int enableHatch, penNo, hatchType, edgeLoop;
            private double angle, lineDist, edgeDist, startOffset, endOffset, lineReduction, loopDist, rotateAngle;

            public int Capture()
            {
                return s_getHatchParam3(ref contour, 1, ref enableHatch, ref penNo, ref hatchType,
                    ref allCalc, ref edge, ref averageLine, ref angle, ref lineDist, ref edgeDist,
                    ref startOffset, ref endOffset, ref lineReduction, ref loopDist, ref edgeLoop,
                    ref loopRev, ref autoRotate, ref rotateAngle, ref cross);
            }

            public int UseDenseMatrixHatch(int matrixPen, double hatchLineMm)
            {
                return s_setHatchParam3(false, 1, 1, matrixPen, 1, false, false, false,
                    0d, hatchLineMm, 0d, 0d, 0d, 0d, 0.03d, 0, false, false, 0d, false);
            }

            public int Restore()
            {
                return s_setHatchParam3(contour, 1, enableHatch, penNo, hatchType,
                    allCalc, edge, averageLine, angle, lineDist, edgeDist, startOffset, endOffset,
                    lineReduction, loopDist, edgeLoop, loopRev, autoRotate, rotateAngle, cross);
            }
        }

        private static int SetTextFont(PlanObject o, string font, double textSpace)
        {
            return s_setTextEntParam4(o.Name, font, o.TextSpacingMode, textSpace, o.FontHeight, o.FontScale, 0d,
                o.LetterSpacing, 0d, 1d, o.Align, o.Bold, o.Italic);
        }

        // Fit entities to the design bounds, preserving the aspect ratio for text
        // (an axis with zero target or zero natural size is left untouched), then move the entity to
        // the design x/y, then rotate non-text entities about the shared rotation center
        // when provided or about their own center. Text rotation is set by lmc1_AddTextToLib.
        private static int Calibrate(PlanObject o, out string failedCall)
        {
            double minx, miny, maxx, maxy, z;
            int rc = s_getEntSize(o.Name, out minx, out miny, out maxx, out maxy, out z);
            if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_GetEntSize"; return rc; }

            double targetX = o.X, targetY = o.Y, targetW = o.Width, targetH = o.Height;
            double targetCenterX = o.X + o.Width / 2d, targetCenterY = o.Y + o.Height / 2d;
            if (o.Kind == "barcode" && o.BarcodeType == DataMatrixBarcodeType && targetW > 0d && targetH > 0d)
            {
                // The template defines a square symbol. Keep its modules square when
                // the device calibration applies different scale factors to the axes.
                targetW = targetH = Math.Min(targetW, targetH);
                targetX = targetCenterX - targetW / 2d;
                targetY = targetCenterY - targetH / 2d;
            }
            if (o.Kind == "text" && o.RotationRad != 0d)
            {
                double cos = Math.Cos(o.RotationRad), sin = Math.Sin(o.RotationRad);
                targetW = o.Width * Math.Abs(cos) + o.Height * Math.Abs(sin);
                targetH = o.Width * Math.Abs(sin) + o.Height * Math.Abs(cos);
                double rotationCx = o.HasRotCenter ? o.RotCx : targetCenterX;
                double rotationCy = o.HasRotCenter ? o.RotCy : targetCenterY;
                double offsetX = targetCenterX - rotationCx, offsetY = targetCenterY - rotationCy;
                targetCenterX = rotationCx + offsetX * cos - offsetY * sin;
                targetCenterY = rotationCy + offsetX * sin + offsetY * cos;
                targetX = targetCenterX - targetW / 2d;
                targetY = targetCenterY - targetH / 2d;
            }

            double natW = maxx - minx;
            double natH = maxy - miny;
            double scaleX = TargetScale(targetW, natW);
            double scaleY = TargetScale(targetH, natH);
            if (o.Kind == "text")
            {
                double uniformScale = Math.Min(scaleX, scaleY);
                scaleX = uniformScale;
                scaleY = uniformScale;
            }
            if (scaleX != 1d || scaleY != 1d)
            {
                rc = s_scaleEnt(o.Name, (minx + maxx) / 2d, (miny + maxy) / 2d, scaleX, scaleY);
                if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_ScaleEnt"; return rc; }
                rc = s_getEntSize(o.Name, out minx, out miny, out maxx, out maxy, out z);
                if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_GetEntSize"; return rc; }
            }

            double dx, dy;
            if (o.Kind == "text")
            {
                double actualCx = (minx + maxx) / 2d, actualCy = (miny + maxy) / 2d;
                double cos = Math.Cos(o.RotationRad), sin = Math.Sin(o.RotationRad);
                double actualLocalWidth;
                if (Math.Abs(cos) > 0.999) actualLocalWidth = maxx - minx;
                else if (Math.Abs(sin) > 0.999) actualLocalWidth = maxy - miny;
                else actualLocalWidth = o.Width * scaleX;
                double alignmentOffset = o.Align == 2 ? (o.Width - actualLocalWidth) / 2d
                    : o.Align == 1 ? 0d : -(o.Width - actualLocalWidth) / 2d;
                dx = targetCenterX + alignmentOffset * cos - actualCx;
                dy = targetCenterY + alignmentOffset * sin - actualCy;
            }
            else
            {
                dx = targetX - minx;
                dy = targetY - miny;
            }
            if (dx != 0d || dy != 0d)
            {
                rc = s_moveEnt(o.Name, dx, dy);
                if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_MoveEnt"; return rc; }
                minx += dx; maxx += dx;
                miny += dy; maxy += dy;
            }

            if (o.RotationRad != 0d && o.Kind != "text")
            {
                double cx = o.HasRotCenter ? o.RotCx : (minx + maxx) / 2d;
                double cy = o.HasRotCenter ? o.RotCy : (miny + maxy) / 2d;
                // RotateEnt accepts degrees. AddTextToLib uses radians.
                rc = s_rotateEnt(o.Name, cx, cy, o.RotationRad * 180d / Math.PI);
                if (rc != Ezd.LMC1_ERR_SUCCESS) { failedCall = "lmc1_RotateEnt"; return rc; }
            }

            failedCall = null;
            return Ezd.LMC1_ERR_SUCCESS;
        }

        private static double TargetScale(double target, double natural)
        {
            if (target <= 0 || natural <= NaturalSizeEpsilon) return 1d; // zero-size axis: skip
            double s = target / natural;
            return s > 0 && !double.IsNaN(s) && !double.IsInfinity(s) ? s : 1d;
        }

        private static Dictionary<string, object> GetAttributes(Dictionary<string, object> d, string what)
        {
            object attrsObj;
            if (!d.TryGetValue("attributes", out attrsObj) || attrsObj == null) return null;
            var attrs = attrsObj as Dictionary<string, object>;
            if (attrs == null) throw new DesignFormatException(what + ": attributes must be a JSON object");
            return attrs;
        }

        private static double[] ParsePoints(Dictionary<string, object> attrs, string what)
        {
            object ptsObj;
            if (attrs == null || !attrs.TryGetValue("points", out ptsObj) || ptsObj == null)
                throw new DesignFormatException(what + ".attributes.points is required");
            var pts = ReadObjectArray(ptsObj, what + ".attributes.points");
            if (pts.Count < 4 || pts.Count % 2 != 0)
                throw new DesignFormatException(what + ".attributes.points must hold at least one (x,y) pair");
            var flat = new double[pts.Count];
            for (int i = 0; i < pts.Count; i++)
                flat[i] = ReqNumberValue(pts[i], what + ".attributes.points[" + i + "]");
            return flat;
        }

        private static string ReqString(Dictionary<string, object> d, string key, string what)
        {
            object v;
            if (d == null || !d.TryGetValue(key, out v) || v == null)
                throw new DesignFormatException(what + ": missing '" + key + "'");
            string s = v as string;
            if (s == null) throw new DesignFormatException(what + ": '" + key + "' must be a string");
            return s;
        }

        private static string OptString(Dictionary<string, object> d, string key, string def)
        {
            object v;
            if (d == null || !d.TryGetValue(key, out v) || v == null) return def;
            string s = v as string;
            return s ?? def;
        }

        private static double ReqNumber(Dictionary<string, object> d, string key, string what)
        {
            object v;
            if (d == null || !d.TryGetValue(key, out v) || v == null)
                throw new DesignFormatException(what + ": missing numeric '" + key + "'");
            return ReqNumberValue(v, what + "." + key);
        }

        private static double ReqNumberValue(object v, string what)
        {
            double n;
            if (!TryNumber(v, out n))
                throw new DesignFormatException(what + " must be a number (got '" + v + "')");
            if (double.IsNaN(n) || double.IsInfinity(n))
                throw new DesignFormatException(what + " must be a finite number");
            return n;
        }

        private static double ReqPositiveNumber(Dictionary<string, object> d, string key, string what)
        {
            double n = ReqNumber(d, key, what);
            if (n <= 0) throw new DesignFormatException(what + "." + key + " must be > 0");
            return n;
        }

        private static double OptNumber(Dictionary<string, object> d, string key, double def)
        {
            object v;
            if (d == null || !d.TryGetValue(key, out v) || v == null) return def;
            double n;
            return TryNumber(v, out n) && !double.IsNaN(n) && !double.IsInfinity(n) ? n : def;
        }

        private static bool OptNumber(Dictionary<string, object> d, string key, out double value)
        {
            object v;
            value = 0;
            if (d == null || !d.TryGetValue(key, out v) || v == null) return false;
            double n;
            if (!TryNumber(v, out n) || double.IsNaN(n) || double.IsInfinity(n)) return false;
            value = n;
            return true;
        }

        private static bool TryNumber(object v, out double n)
        {
            n = 0;
            if (v == null || v is bool) return false;
            if (v is double) { n = (double)v; return true; }
            string s = v as string;
            if (s != null)
                return double.TryParse(s, NumberStyles.Float, CultureInfo.InvariantCulture, out n);
            try
            {
                n = Convert.ToDouble(v, CultureInfo.InvariantCulture);
                return true;
            }
            catch (Exception)
            {
                return false;
            }
        }

        private static int ReqInt(Dictionary<string, object> d, string key, string what, int min, int max)
        {
            object v;
            if (d == null || !d.TryGetValue(key, out v) || v == null)
                throw new DesignFormatException(what + ": missing '" + key + "'");
            return CheckedInt(v, what + "." + key, min, max);
        }

        private static int OptInt(Dictionary<string, object> d, string key, int min, int max, int def, string what)
        {
            object v;
            if (d == null || !d.TryGetValue(key, out v) || v == null) return def;
            return CheckedInt(v, what + "." + key, min, max);
        }

        private static int CheckedInt(object v, string what, int min, int max)
        {
            double n;
            if (!TryNumber(v, out n) || double.IsNaN(n) || double.IsInfinity(n))
                throw new DesignFormatException(what + " must be an integer");
            int i = (int)Math.Round(n);
            if (i < min || i > max)
                throw new DesignFormatException(what + " must be within " + min + ".." + max);
            return i;
        }

        private static bool OptBool(Dictionary<string, object> d, string key, bool def)
        {
            object v;
            if (d == null || !d.TryGetValue(key, out v) || v == null) return def;
            if (v is bool) return (bool)v;
            string s = v as string;
            if (s != null)
            {
                bool b;
                if (bool.TryParse(s, out b)) return b;
                return def;
            }
            double n;
            return TryNumber(v, out n) ? n != 0 : def;
        }

        private sealed class PenState
        {
            private readonly int pen;
            private readonly StringBuilder name = new StringBuilder(256);
            private int color, loops, frequency, startDelay, laserOffDelay, endDelay, polygonDelay;
            private int minJumpDelay, maxJumpDelay, spiWave, yagMode, pulseCount;
            private bool disabled, useDefault, spiContinuous, pulsePointMode, acceleration, wobble;
            private double speed, current, pulseWidth, jumpSpeed, jumpLimit, pointTime;
            private double endCompensation, accelerationDistance, breakAngle, wobbleDiameter, wobbleDistance;
            public double Power { get; private set; }
            public double Speed { get { return speed; } }

            public PenState(int pen)
            {
                this.pen = pen;
                double power = 0;
                Check(s_getPenParam4(pen, name, ref color, ref disabled, ref useDefault, ref loops,
                    ref speed, ref power, ref current, ref frequency, ref pulseWidth, ref startDelay,
                    ref laserOffDelay, ref endDelay, ref polygonDelay, ref jumpSpeed, ref minJumpDelay,
                    ref maxJumpDelay, ref jumpLimit, ref pointTime, ref spiContinuous, ref spiWave,
                    ref yagMode, ref pulsePointMode, ref pulseCount, ref acceleration, ref endCompensation,
                    ref accelerationDistance, ref breakAngle, ref wobble, ref wobbleDiameter, ref wobbleDistance),
                    "lmc1_GetPenParam4");
                Power = power;
            }

            public string Describe()
            {
                return string.Format(CultureInfo.InvariantCulture,
                    "pen={0}, useDefault={1}, disabled={2}, loops={3}, speed={4} mm/s, " +
                    "power={5} %, current={6} A, frequency={7} Hz, pulseWidth={8} us, " +
                    "onDelay={9} us, offDelay={10} us, endDelay={11} us, cornerDelay={12} us",
                    pen, useDefault, disabled, loops, Speed, Power, current, frequency, pulseWidth,
                    startDelay, laserOffDelay, endDelay, polygonDelay);
            }

            private void Check(int code, string operation)
            {
                if (code != Ezd.LMC1_ERR_SUCCESS)
                    throw new InvalidOperationException(operation + " for pen " + pen + " failed (" + code +
                        "): " + Ezd.Message(code));
            }
        }

        private static void LogMarkPenParameters(int[] pens)
        {
            foreach (int pen in pens)
            {
                if (s_getPenParam4 == null)
                {
                    InitDiagnostic("SDK pen readback unavailable: lmc1_GetPenParam4 is not exported");
                    return;
                }
                try
                {
                    InitDiagnostic("SDK pen readback before mark: " + new PenState(pen).Describe());
                }
                catch (Exception ex)
                {
                    InitDiagnostic("SDK pen readback unavailable for pen=" + pen + ": " + ex.Message);
                }
            }
        }

        private static void CmdMark(object id, Dictionary<string, object> ps)
        {
            int[] pens;
            lock (StateLock)
            {
                if (s_closed) { RespondError(id, "CLOSED", "bridge already closed", null); return; }
                if (s_initHung) { RespondError(id, "INIT_HUNG", "SDK initialization is stuck; only close is available", null); return; }
                if (!s_initialized) { RespondError(id, "NOT_INITIALIZED", "SDK not initialized", null); return; }
                if (s_marking) { RespondError(id, "ALREADY_MARKING", "a mark job is already running", null); return; }
                pens = s_designPens;
                s_marking = true;
                s_markGeneration++;
            }

            bool fly = GetBool(ps, "fly", false);
            int generation = s_markGeneration;
            LogMarkPenParameters(pens);

            RespondOk(id, new Dictionary<string, object>
            {
                {"started", true},
                {"fly", fly},
                {"generation", generation}
            });

            ThreadPool.QueueUserWorkItem(_ =>
            {
                int rc = Ezd.LMC1_ERR_UNKNOW;
                Exception failure = null;
                try
                {
                    rc = s_mark(fly);
                }
                catch (Exception ex)
                {
                    failure = ex;
                }
                lock (StateLock)
                {
                    if (generation == s_markGeneration) s_marking = false;
                }
                if (failure != null)
                {
                    EmitEvent("markFinished", new Dictionary<string, object>
                    {
                        {"code", Ezd.LMC1_ERR_UNKNOW},
                        {"error", failure.GetType().Name + ": " + failure.Message}
                    });
                }
                else
                {
                    EmitEvent("markFinished", new Dictionary<string, object>
                    {
                        {"code", rc},
                        {"message", Ezd.Message(rc)}
                    });
                }
            });
        }

        private static void CmdRedLight(object id)
        {
            lock (StateLock)
            {
                if (s_closed) { RespondError(id, "CLOSED", "bridge already closed", null); return; }
                if (s_initHung) { RespondError(id, "INIT_HUNG", "SDK initialization is stuck; only close is available", null); return; }
                if (!s_initialized) { RespondError(id, "NOT_INITIALIZED", "SDK not initialized", null); return; }
                if (s_marking) { RespondError(id, "ALREADY_MARKING", "a mark job is already running", null); return; }
                if (s_redLightMark == null)
                {
                    RespondError(id, "DLL_BIND_FAILED", "MarkEzd.dll is missing lmc1_RedLightMark", null);
                    return;
                }
                s_marking = true;
                s_markGeneration++;
            }

            int generation = s_markGeneration;
            RespondOk(id, new Dictionary<string, object>
            {
                {"started", true},
                {"redLight", true},
                {"generation", generation}
            });

            ThreadPool.QueueUserWorkItem(_ =>
            {
                int rc = Ezd.LMC1_ERR_UNKNOW;
                Exception failure = null;
                try
                {
                    rc = Ezd.LMC1_ERR_SUCCESS;
                    while (true)
                    {
                        lock (StateLock)
                        {
                            if (generation != s_markGeneration || !s_marking) break;
                        }
                        rc = s_redLightMark();
                        if (rc == Ezd.LMC1_ERR_USERSTOP)
                        {
                            rc = Ezd.LMC1_ERR_SUCCESS;
                            break;
                        }
                        if (rc != Ezd.LMC1_ERR_SUCCESS) break;
                        Thread.Sleep(10);
                    }
                }
                catch (Exception ex)
                {
                    failure = ex;
                }
                lock (StateLock)
                {
                    if (generation == s_markGeneration) s_marking = false;
                }
                if (failure != null)
                {
                    EmitEvent("markFinished", new Dictionary<string, object>
                    {
                        {"code", Ezd.LMC1_ERR_UNKNOW},
                        {"error", failure.GetType().Name + ": " + failure.Message}
                    });
                }
                else
                {
                    EmitEvent("markFinished", new Dictionary<string, object>
                    {
                        {"code", rc},
                        {"message", Ezd.Message(rc)}
                    });
                }
            });
        }

        private static void CmdStop(object id)
        {
            lock (StateLock)
            {
                if (s_closed) { RespondError(id, "CLOSED", "bridge already closed", null); return; }
                if (s_initHung) { RespondError(id, "INIT_HUNG", "SDK initialization is stuck; only close is available", null); return; }
                if (!s_initialized) { RespondError(id, "NOT_INITIALIZED", "SDK not initialized", null); return; }
                if (!s_marking) { RespondError(id, "NOT_MARKING", "no mark job is running", null); return; }
                s_marking = false;
                s_markGeneration++;
            }
            // Invalidate the red-light loop before stopping the SDK so a completed stop
            // cannot be followed by another red-light iteration.
            int rc = s_stopMark();
            if (rc != Ezd.LMC1_ERR_SUCCESS)
            {
                RespondError(id, "SDK_ERROR", "lmc1_StopMark failed: " + Ezd.Message(rc), rc);
                return;
            }
            RespondOk(id, new Dictionary<string, object> {{"stopped", true}});
        }

        private static void CmdClose(object id)
        {
            lock (StateLock)
            {
                if (s_closed) { RespondError(id, "CLOSED", "bridge already closed", null); return; }
                if (s_marking) { RespondError(id, "BUSY_MARKING", "stop the running mark job before close", null); return; }
                s_closed = true;
                s_initialized = false;
            }
            int rc = ShutdownSdk();
            if (rc == Ezd.LMC1_ERR_SUCCESS)
            {
                RespondOk(id, new Dictionary<string, object> {{"closed", true}});
            }
            else
            {
                RespondError(id, "SDK_ERROR", "lmc1_Close failed: " + Ezd.Message(rc), rc);
            }
        }

        // lmc1_Close must never be invoked twice; guarded by s_closed.
        // The SDK DLLs must NOT be FreeLibrary'd mid-process: unloading and reloading
        // them breaks their DllMain (verified empirically: loads then fail with
        // win32 error 126). Process exit is the only safe unload point.
        private static int ShutdownSdk()
        {
            int rc = Ezd.LMC1_ERR_SUCCESS;
            if (s_close != null)
            {
                try { rc = s_close(); }
                catch { rc = Ezd.LMC1_ERR_UNKNOW; }
                s_close = null;
            }
            lock (StateLock)
            {
                s_initialized = false;
                s_marking = false;
            }
            return rc;
        }
    }
}
