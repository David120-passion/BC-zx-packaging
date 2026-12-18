using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace EzdOptimizer
{
    internal static class Program
    {
        internal static readonly Encoding Utf8 = new UTF8Encoding(true);
#if BATCH_SIDE
        internal const string Title = "EZD 侧面批量优化";
        internal const string Intro = "批量关闭侧面文字填充，并将 Logo 扫描线合为原生填充对象。";
#elif TEXT_CONTOUR
        internal const string Title = "R2 侧面文字轮廓对照";
        internal const string Intro = "关闭侧面文字的额外填充，保留字形轮廓。优化结果另存为副本。";
#elif TEXT_FILL
        internal const string Title = "R2 侧面文字填充优化";
        internal const string Intro = "将侧面文字的 0.03 mm 填充间距调到 0.04 mm，结果另存为副本。";
#elif NATIVE_FILL
        internal const string Title = "R2 Logo 原生填充优化";
        internal const string Intro = "将 R2 侧面 Logo 替换成一个原生填充对象，原文件只读。";
#else
        internal const string Title = "EZD 扫描走线优化";
        internal const string Intro = "重排扫描线以缩短空跳，优化结果另存为 EZD 副本。";
#endif

        [STAThread]
        private static int Main(string[] args)
        {
            if (args.Length == 5 && args[0] == "--worker")
            {
                int status = 1;
                var thread = new Thread(() => status = Worker(args[1], args[2], args[3], args[4]));
                thread.SetApartmentState(ApartmentState.MTA);
                thread.Start();
                thread.Join();
                return status;
            }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new OptimizerWindow());
            return 0;
        }

        internal static string StagePath(string folder, string log)
        {
            return Path.Combine(folder, "." + Path.GetFileNameWithoutExtension(log) + ".ezd");
        }

        internal static string LogPath(string token)
        {
            return Path.Combine(Path.GetTempPath(), "ezd-optimizer-" + token + ".txt");
        }

        internal static string SnapshotPath(string log)
        {
            return Path.ChangeExtension(log, ".input.ezd");
        }

        private static int Worker(string source, string destination, string sdkDirectory, string token)
        {
            Guid nonce;
            if (!Guid.TryParseExact(token, "N", out nonce))
                return 2;
            string log = LogPath(token), snapshot = SnapshotPath(log), stage = StagePath(destination, log);
            if (new[] { log, snapshot, stage }.Any(path =>
                    String.Equals(Path.GetFullPath(source), Path.GetFullPath(path), StringComparison.OrdinalIgnoreCase)))
                return 2;
            try
            {
                Action<string> progress = message => File.WriteAllText(log, message, Utf8);
#if BATCH_SIDE
                File.WriteAllText(log, BatchSide.Run(source, destination, sdkDirectory, snapshot, stage, progress), Utf8);
#elif TEXT_FILL
                File.WriteAllText(log, TextFill.Run(source, destination, sdkDirectory, snapshot, stage, progress), Utf8);
#elif NATIVE_FILL
                File.WriteAllText(log, NativeFill.Run(source, destination, sdkDirectory, snapshot, stage, progress), Utf8);
#else
                File.WriteAllText(log, Optimizer.Run(source, destination, sdkDirectory, snapshot, stage, progress), Utf8);
#endif
                return 0;
            }
            catch (Exception ex)
            {
                File.WriteAllText(log, ex.Message, Utf8);
                return 1;
            }
        }
    }

    internal sealed class OptimizerWindow : Form
    {
        private readonly TextBox input = new TextBox();
        private readonly TextBox destination = new TextBox();
        private readonly TextBox sdk = new TextBox();
        private readonly TextBox report = new TextBox();
        private readonly Button optimize = new Button { Text = "优化并另存", AutoSize = true, MinimumSize = new Size(124, 36) };
        private readonly Button open = new Button { Text = "打开输出文件夹", AutoSize = true, MinimumSize = new Size(140, 36) };
        private readonly Button pickInput = new Button { Text = "选择文件…", AutoSize = true };
        private readonly Button pickFolder = new Button { Text = "选择文件夹…", AutoSize = true };
        private readonly Button pickSdk = new Button { Text = "选择文件夹…", AutoSize = true };
        private bool working;
        private string lastOutputFolder;

        public OptimizerWindow()
        {
            Text = Program.Title;
            Font = new Font("Microsoft YaHei UI", 10f);
            AutoScaleMode = AutoScaleMode.Font;
            BackColor = Color.White;
            ClientSize = new Size(760, 427);
            MinimumSize = new Size(580, 395);
            StartPosition = FormStartPosition.CenterScreen;

            var layout = new TableLayoutPanel { Dock = DockStyle.Fill, Padding = new Padding(20), ColumnCount = 3, RowCount = 7 };
            layout.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            layout.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            for (int i = 0; i < 5; i++) layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));

            var heading = new Label { Text = Program.Title, Font = new Font(Font.FontFamily, 17f, FontStyle.Bold),
                AutoSize = true, Margin = new Padding(0, 0, 0, 8) };
            var details = new Label { Text = Program.Intro,
                AutoSize = true, ForeColor = Color.FromArgb(71, 85, 105), Margin = new Padding(0, 0, 0, 15) };
            layout.Controls.Add(heading, 0, 0);
            layout.SetColumnSpan(heading, 3);
            layout.Controls.Add(details, 0, 1);
            layout.SetColumnSpan(details, 3);

#if BATCH_SIDE
            pickInput.Text = "选择文件夹…";
            AddChoice(layout, "源文件夹", input, pickInput, 2);
#else
            AddChoice(layout, "EZD 文件", input, pickInput, 2);
#endif
            AddChoice(layout, "输出文件夹", destination, pickFolder, 3);
            AddChoice(layout, "已授权 SDK", sdk, pickSdk, 4);
            report.Multiline = true;
            report.ReadOnly = true;
            report.BackColor = Color.FromArgb(246, 248, 251);
            report.ScrollBars = ScrollBars.Vertical;
            report.Dock = DockStyle.Fill;
            report.Margin = new Padding(0, 10, 0, 10);
#if BATCH_SIDE
            report.Text = "请选择源文件夹、输出文件夹和付费电脑上的 EZCAD2 SDK 文件夹。";
#else
            report.Text = "请选择一个 EZD 文件、输出文件夹和付费电脑上的 EZCAD2 SDK 文件夹。";
#endif
            layout.Controls.Add(report, 0, 5);
            layout.SetColumnSpan(report, 3);

            var actions = new FlowLayoutPanel { Dock = DockStyle.Fill, AutoSize = true, WrapContents = false, Margin = new Padding(0) };
            optimize.BackColor = Color.FromArgb(21, 78, 155);
            optimize.ForeColor = Color.White;
            optimize.FlatStyle = FlatStyle.Flat;
            open.Enabled = false;
            actions.Controls.Add(optimize);
            actions.Controls.Add(open);
            layout.Controls.Add(actions, 0, 6);
            layout.SetColumnSpan(actions, 3);
            Controls.Add(layout);
            AcceptButton = optimize;

            pickInput.Click += (sender, e) =>
            {
#if BATCH_SIDE
                using (var picker = new FolderBrowserDialog { Description = "选择包含侧面 EZD 的文件夹" })
                {
                    if (Directory.Exists(input.Text)) picker.SelectedPath = input.Text;
                    if (picker.ShowDialog(this) == DialogResult.OK) input.Text = picker.SelectedPath;
                }
#else
                using (var picker = new OpenFileDialog { Filter = "EZD 文件 (*.ezd)|*.ezd", Multiselect = false, CheckFileExists = true })
                    if (picker.ShowDialog(this) == DialogResult.OK) input.Text = picker.FileName;
#endif
            };
            pickFolder.Click += (sender, e) =>
            {
                using (var picker = new FolderBrowserDialog { Description = "选择保存优化副本的文件夹", ShowNewFolderButton = true })
                {
                    if (Directory.Exists(destination.Text)) picker.SelectedPath = destination.Text;
                    else if (Directory.Exists(input.Text)) picker.SelectedPath = input.Text;
                    else if (File.Exists(input.Text)) picker.SelectedPath = Path.GetDirectoryName(input.Text);
                    if (picker.ShowDialog(this) == DialogResult.OK) destination.Text = picker.SelectedPath;
                }
            };
            pickSdk.Click += (sender, e) =>
            {
                using (var picker = new FolderBrowserDialog { Description = "选择含 MarkEzd.dll 的已授权 EZCAD2 SDK 文件夹" })
                {
                    if (Directory.Exists(sdk.Text)) picker.SelectedPath = sdk.Text;
                    if (picker.ShowDialog(this) == DialogResult.OK) sdk.Text = picker.SelectedPath;
                }
            };
            optimize.Click += async (sender, e) => await Optimize();
            open.Click += (sender, e) =>
            {
                if (Directory.Exists(lastOutputFolder))
                    Process.Start(new ProcessStartInfo(lastOutputFolder) { UseShellExecute = true });
            };
            FormClosing += (sender, e) => { if (working) e.Cancel = true; };
        }

        private static void AddChoice(TableLayoutPanel panel, string label, TextBox path, Button button, int row)
        {
            panel.Controls.Add(new Label { Text = label, AutoSize = true, Anchor = AnchorStyles.Left }, 0, row);
            path.Anchor = AnchorStyles.Left | AnchorStyles.Right;
            panel.Controls.Add(path, 1, row);
            panel.Controls.Add(button, 2, row);
        }

        private async Task Optimize()
        {
            string source = input.Text.Trim().Trim('"');
            string folder = destination.Text.Trim().Trim('"');
#if BATCH_SIDE
            if (!Directory.Exists(source))
            {
                report.Text = "请选择包含侧面 EZD 的文件夹。";
                return;
            }
#else
            if (!File.Exists(source) || !String.Equals(Path.GetExtension(source), ".ezd", StringComparison.OrdinalIgnoreCase))
            {
                report.Text = "请选择一个有效的 EZD 文件。";
                return;
            }
#endif
            if (!Directory.Exists(folder))
            {
                report.Text = "请选择一个存在的输出文件夹。";
                return;
            }

            string sdkFolder = sdk.Text.Trim().Trim('"');
            if (!Directory.Exists(sdkFolder) || !File.Exists(Path.Combine(sdkFolder, "MarkEzd.dll")) ||
                !File.Exists(Path.Combine(sdkFolder, "Lmc1.dll")) || !File.Exists(Path.Combine(sdkFolder, "EZCAD.CFG")))
            {
                report.Text = "请选择含 MarkEzd.dll、Lmc1.dll 和 EZCAD.CFG 的已授权 EZCAD2 SDK 文件夹。";
                return;
            }

            string token = Guid.NewGuid().ToString("N");
            string log = Program.LogPath(token);
            sdkFolder = Path.GetFullPath(sdkFolder);
            source = Path.GetFullPath(source);
            folder = Path.GetFullPath(folder);
            working = true;
            optimize.Enabled = pickInput.Enabled = pickFolder.Enabled = pickSdk.Enabled = open.Enabled = false;
            input.ReadOnly = destination.ReadOnly = sdk.ReadOnly = true;
            report.Text = "正在分析并核验 EZD，请稍候…";
            try
            {
                int exitCode = await Task.Run(() => ExecuteWorker(source, folder, sdkFolder, token, log));
                string result = File.Exists(log) ? File.ReadAllText(log, Program.Utf8) : "";
                if (exitCode == 0)
                {
                    report.Text = result;
                    if (result.StartsWith("已输出并核验", StringComparison.Ordinal))
#if BATCH_SIDE
                        lastOutputFolder = result.Split(new[] { "\r\n" }, StringSplitOptions.None)[1];
#elif NATIVE_FILL || TEXT_FILL
                        lastOutputFolder = Path.GetDirectoryName(result.Split(new[] { "\r\n" }, StringSplitOptions.None)[1]);
#else
                        lastOutputFolder = folder;
#endif
                }
                else
                {
                    string reason = exitCode == 1 ? result : "SDK 进程异常退出，代码 " + exitCode + "。\r\n" + result;
                    report.Text = "优化失败\r\n" + reason;
                }
            }
            catch (Exception ex)
            {
                report.Text = "优化失败\r\n" + ex.Message;
            }
            finally
            {
                try
                {
                    File.Delete(log);
                    File.Delete(Program.SnapshotPath(log));
                    File.Delete(Program.StagePath(folder, log));
#if BATCH_SIDE
                    BatchSide.DeleteStage(BatchSide.StageFolder(Program.StagePath(folder, log)));
#elif TEXT_FILL
                    TextFill.DeleteStage(TextFill.StageFolder(Program.StagePath(folder, log)));
#elif NATIVE_FILL
                    NativeFill.DeleteStage(NativeFill.StageFolder(Program.StagePath(folder, log)));
#endif
                }
                catch (UnauthorizedAccessException) { }
                catch (IOException) { }
                working = false;
                optimize.Enabled = pickInput.Enabled = pickFolder.Enabled = pickSdk.Enabled = true;
                open.Enabled = Directory.Exists(lastOutputFolder);
                input.ReadOnly = destination.ReadOnly = sdk.ReadOnly = false;
            }
        }

        private static int ExecuteWorker(string source, string folder, string sdkFolder, string token, string log)
        {
            var start = new ProcessStartInfo(Application.ExecutablePath)
            {
                Arguments = "--worker " + String.Join(" ", new[] { source, folder, sdkFolder, token }.Select(QuotePath)),
                UseShellExecute = false,
                CreateNoWindow = true
            };
            using (Process process = Process.Start(start))
            {
#if BATCH_SIDE
                const int timeoutSeconds = 300;
#else
                const int timeoutSeconds = 60;
#endif
                if (process.WaitForExit(timeoutSeconds * 1000))
                    return process.ExitCode;
                process.Kill();
                process.WaitForExit();
                string phase = File.Exists(log) ? File.ReadAllText(log, Program.Utf8) : "启动 SDK";
                throw new TimeoutException("SDK 操作超过 " + timeoutSeconds + " 秒，最后一步为「" + phase + "」。");
            }
        }

        private static string QuotePath(string path)
        {
            int trailingSlashes = path.Length - path.TrimEnd('\\').Length;
            return "\"" + path + new string('\\', trailingSlashes) + "\"";
        }
    }
}
