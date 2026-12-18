using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;

internal sealed class MigrationWindow : Form
{
#if EZD_CODE_EXPRESSIONS
    private const string WindowTitle = "EZCAD2 码表达式批量转换";
    private const string StartText = "开始转换";
    private const string OutputPrefix = "ezd-code-expressions-";
    private const string ReportName = "conversion-report.json";
    private const string HelpText = "请先退出 EZCAD2 和激光打标客户端。转换后的 EZD 和表达式文件会一起保存在新文件夹。";
#else
    private const string WindowTitle = "EZCAD2 模板迁移";
    private const string StartText = "开始迁移";
    private const string OutputPrefix = "renamed-ezd-";
    private const string ReportName = "verification.json";
    private const string HelpText = "请先退出 EZCAD2 和激光打标客户端。迁移结果会保存在输出位置下的新文件夹中。";
#endif
    private readonly TextBox source = new TextBox { Dock = DockStyle.Fill };
    private readonly TextBox destination = new TextBox { Dock = DockStyle.Fill };
    private readonly TextBox sdk = new TextBox { Dock = DockStyle.Fill };
    private readonly TextBox messages = new TextBox
    {
        Dock = DockStyle.Fill,
        Multiline = true,
        ReadOnly = true,
        ScrollBars = ScrollBars.Vertical
    };
    private readonly Button run = new Button { AutoSize = true, Text = StartText };
    private readonly Button open = new Button { AutoSize = true, Text = "打开结果文件夹", Enabled = false };
    private readonly Label status = new Label { AutoSize = true, Anchor = AnchorStyles.Left };
    private readonly TableLayoutPanel paths = new TableLayoutPanel { ColumnCount = 3, Dock = DockStyle.Fill, AutoSize = true };
    private string resultDirectory;
    private bool running;

    public MigrationWindow()
    {
        Text = WindowTitle;
        StartPosition = FormStartPosition.CenterScreen;
        ClientSize = new Size(740, 490);
        MinimumSize = new Size(590, 400);
        AutoScaleMode = AutoScaleMode.Font;

        paths.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        paths.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        paths.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));

        AddFolder(0, "原始 EZD 文件夹", source);
        AddFolder(1, "输出位置", destination);
        AddFolder(2, "EZCAD2 SDK 文件夹", sdk);
        destination.Text = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);

        string adjacentSdk = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "laser-sdk");
        if (HasSdk(adjacentSdk)) sdk.Text = adjacentSdk;

        var actions = new FlowLayoutPanel { Dock = DockStyle.Fill, AutoSize = true, WrapContents = false };
        actions.Controls.AddRange(new Control[] { run, open, status });
        var layout = new TableLayoutPanel
        {
            ColumnCount = 1, RowCount = 4, Dock = DockStyle.Fill, Padding = new Padding(12)
        };
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        layout.Controls.Add(new Label
        {
            AutoSize = true, Margin = new Padding(3, 3, 3, 9),
            Text = HelpText
        }, 0, 0);
        layout.Controls.Add(paths, 0, 1);
        layout.Controls.Add(actions, 0, 2);
        layout.Controls.Add(messages, 0, 3);
        Controls.Add(layout);
        AcceptButton = run;

        run.Click += (sender, args) => RunMigration();
        open.Click += (sender, args) =>
        {
            if (Directory.Exists(resultDirectory)) Process.Start(resultDirectory);
        };
        FormClosing += (sender, args) => { if (running) args.Cancel = true; };
    }

    private void AddFolder(int row, string label, TextBox field)
    {
        paths.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        paths.Controls.Add(new Label { AutoSize = true, Anchor = AnchorStyles.Left, Text = label }, 0, row);
        paths.Controls.Add(field, 1, row);
        var browse = new Button { AutoSize = true, Text = "选择文件夹" };
        browse.Click += (sender, args) =>
        {
            using (var picker = new FolderBrowserDialog
            {
                Description = "选择" + label,
                SelectedPath = Directory.Exists(field.Text) ? field.Text : "",
                ShowNewFolderButton = field == destination
            })
            {
                if (picker.ShowDialog(this) == DialogResult.OK) field.Text = picker.SelectedPath;
            }
        };
        paths.Controls.Add(browse, 2, row);
    }

    private static bool HasSdk(string path)
    {
        return Directory.Exists(path) && File.Exists(Path.Combine(path, "MarkEzd.dll"))
            && File.Exists(Path.Combine(path, "EZCAD.CFG"));
    }

    private async void RunMigration()
    {
        string sourcePath = source.Text.Trim().Trim('"');
        string outputParent = destination.Text.Trim().Trim('"');
        string sdkPath = sdk.Text.Trim().Trim('"');
        if (!Directory.Exists(sourcePath))
        {
            status.Text = "请选择原始 EZD 文件夹。";
            return;
        }
        if (!Directory.Exists(outputParent))
        {
            status.Text = "请选择输出位置。";
            return;
        }
        if (!HasSdk(sdkPath))
        {
            status.Text = "请选择包含 MarkEzd.dll 和 EZCAD.CFG 的文件夹。";
            return;
        }
        sourcePath = Path.GetFullPath(sourcePath);
        sdkPath = Path.GetFullPath(sdkPath);
        string outputPath = Path.Combine(Path.GetFullPath(outputParent),
            OutputPrefix + DateTime.Now.ToString("yyyyMMdd-HHmmss-fff"));

        messages.Clear();
        status.Text = "正在处理并验证…";
        running = true;
        paths.Enabled = run.Enabled = open.Enabled = false;
        resultDirectory = outputPath;
        try
        {
            AppendMessage("输出目录  " + outputPath);
#if EZD_CODE_EXPRESSIONS
            var convert = new Func<string, string, string, Action<string>, int>(MigrationRunner.RunCodeExpressions);
#else
            var convert = new Func<string, string, string, Action<string>, int>(MigrationRunner.Run);
#endif
            int code = await Task.Run(() => convert(sourcePath, outputPath, sdkPath, message =>
                BeginInvoke(new Action<string>(AppendMessage), message)));
            status.Text = code == 0 ? "处理完成，验证通过。" : "处理未全部通过，请查看日志。";
            string report = Path.Combine(outputPath, ReportName);
            if (File.Exists(report)) AppendMessage("验证报告  " + report);
        }
        catch (Exception e)
        {
            status.Text = "处理未完成，请查看日志。";
            AppendMessage(e.Message);
        }
        finally
        {
            running = false;
            paths.Enabled = run.Enabled = true;
            open.Enabled = Directory.Exists(outputPath);
        }
    }

    private void AppendMessage(string message)
    {
        messages.AppendText(message + Environment.NewLine);
    }

    [STAThread]
    private static void Main()
    {
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.Run(new MigrationWindow());
    }
}
