using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Runtime.Serialization;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

internal sealed class OnlineSetup : Form
{
    private readonly ComboBox language = new ComboBox();
    private readonly TextBox token = new TextBox();
    private readonly Label heading = new Label();
    private readonly Label instructions = new Label();
    private readonly Label languageLabel = new Label();
    private readonly Label tokenLabel = new Label();
    private readonly Label status = new Label();
    private readonly ProgressBar progress = new ProgressBar();
    private readonly Button install = new Button();
    private readonly Button cancel = new Button();
    private CancellationTokenSource pending;
    private bool childRunning;

    [STAThread]
    private static void Main()
    {
        ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.Run(new OnlineSetup());
    }

    internal OnlineSetup()
    {
        AutoScaleMode = AutoScaleMode.Font;
        Font = new Font("Segoe UI", 10);
        MinimumSize = new Size(610, 365);
        ClientSize = new Size(610, 340);
        StartPosition = FormStartPosition.CenterScreen;
        MaximizeBox = false;
        Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);

        var layout = new TableLayoutPanel
        {
            Dock = DockStyle.Fill, Padding = new Padding(22), ColumnCount = 2, RowCount = 7
        };
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 135));
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 66));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 36));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 36));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 62));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 23));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        Controls.Add(layout);

        heading.Font = new Font(Font, FontStyle.Bold);
        foreach (Label label in new[] { heading, instructions, status, languageLabel, tokenLabel })
        {
            label.Dock = DockStyle.Fill;
            label.TextAlign = ContentAlignment.MiddleLeft;
            label.AutoSize = true;
        }
        AddFullRow(layout, heading, 0);
        AddFullRow(layout, instructions, 1);
        layout.Controls.Add(languageLabel, 0, 2);
        layout.Controls.Add(language, 1, 2);
        layout.Controls.Add(tokenLabel, 0, 3);
        layout.Controls.Add(token, 1, 3);
        AddFullRow(layout, status, 4);
        progress.Dock = DockStyle.Fill;
        AddFullRow(layout, progress, 5);

        language.DropDownStyle = ComboBoxStyle.DropDownList;
        language.Items.AddRange(new object[] { "English", "Türkçe" });
        language.SelectedIndex = 0;
        language.SelectedIndexChanged += (sender, args) => UpdateLanguage();
        token.Dock = DockStyle.Fill;
        token.UseSystemPasswordChar = true;
        token.Text = Environment.GetEnvironmentVariable("CARO_KANN_GITHUB_TOKEN") ?? "";

        var buttons = new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.RightToLeft };
        foreach (Button button in new[] { cancel, install })
        {
            button.AutoSize = true;
            button.MinimumSize = new Size(105, 30);
            buttons.Controls.Add(button);
        }
        AddFullRow(layout, buttons, 6);
        AcceptButton = install;
        install.Click += async (sender, args) => await InstallAsync();
        cancel.Click += (sender, args) =>
        {
            if (pending != null)
                pending.Cancel();
            else
                Close();
        };
        FormClosing += (sender, args) =>
        {
            if (pending != null)
            {
                args.Cancel = true;
                if (!childRunning)
                    pending.Cancel();
            }
        };
        UpdateLanguage();
    }

    private static void AddFullRow(TableLayoutPanel layout, Control control, int row)
    {
        layout.Controls.Add(control, 0, row);
        layout.SetColumnSpan(control, 2);
    }

    private bool Turkish { get { return language.SelectedIndex == 1; } }

    private string Phrase(string english, string turkish)
    {
        return Turkish ? turkish : english;
    }

    private void UpdateLanguage()
    {
        Text = Phrase("Caro-Kann Setup", "Caro-Kann Kurulumu");
        heading.Text = Phrase("Install Caro-Kann", "Caro-Kann'ı kur");
        instructions.Text = Phrase(
            "This wizard downloads the latest stable release from GitHub. For the private repository, enter a GitHub token with Contents: Read access.",
            "Sihirbaz GitHub'daki en güncel kararlı sürümü indirir. Özel depo için Contents: Read yetkili bir GitHub erişim anahtarı girin.");
        languageLabel.Text = Phrase("Setup language", "Kurulum dili");
        tokenLabel.Text = Phrase("GitHub token", "GitHub anahtarı");
        install.Text = Phrase("Download and install", "İndir ve kur");
        cancel.Text = Phrase("Cancel", "İptal");
        status.Text = "";
    }

    private async Task InstallAsync()
    {
        if (!Environment.Is64BitOperatingSystem || Environment.OSVersion.Version.Major < 10)
        {
            status.Text = Phrase("Windows 10 or later (x64) is required.", "Windows 10 veya üzeri (x64) gerekir.");
            return;
        }

        string directory = null;
        string file = null;
        bool installed = false;
        pending = new CancellationTokenSource();
        install.Enabled = language.Enabled = token.Enabled = false;
        progress.Value = 0;
        try
        {
            string credential = token.Text.Trim();
            status.Text = Phrase("Checking GitHub for the latest release…", "GitHub'da en güncel sürüm aranıyor…");
            using (var handler = new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false })
            using (var http = new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(45) })
            {
                var releases = new GitHubRelease(http);
                var asset = await releases.LatestAsync(credential, pending.Token);
                directory = Path.Combine(Path.GetTempPath(), "Caro-Kann-" + Guid.NewGuid().ToString("N"));
                Directory.CreateDirectory(directory);
                file = Path.Combine(directory, asset.Name);
                status.Text = Phrase("Downloading ", "İndiriliyor: ") + asset.Name;
                await releases.DownloadAsync(asset, credential, file, new Progress<int>(value => progress.Value = value), pending.Token);
            }
            pending.Token.ThrowIfCancellationRequested();
            childRunning = true;
            cancel.Enabled = false;
            status.Text = Phrase("Complete the installation in the setup window.", "Kurulum penceresindeki adımları tamamlayın.");
            var start = new ProcessStartInfo(file, Turkish ? "/LANG=turkish" : "/LANG=english")
            {
                UseShellExecute = false,
                WorkingDirectory = directory
            };
            start.EnvironmentVariables.Remove("CARO_KANN_GITHUB_TOKEN");
            using (Process process = Process.Start(start))
            {
                await Task.Run(() => process.WaitForExit());
                installed = process.ExitCode == 0;
            }
            if (!installed)
                status.Text = Phrase("Setup did not complete. You can retry.", "Kurulum tamamlanmadı. Yeniden deneyebilirsiniz.");
        }
        catch (SetupFailure failure)
        {
            status.Text = FailureMessage(failure.Message);
        }
        catch (Exception exception)
        {
            if (!(exception is HttpRequestException || exception is IOException ||
                  exception is UnauthorizedAccessException || exception is SerializationException ||
                  exception is OperationCanceledException || exception is ObjectDisposedException ||
                  exception is FormatException || exception is System.ComponentModel.Win32Exception))
                throw;
            status.Text = pending.IsCancellationRequested
                ? Phrase("Download canceled.", "İndirme iptal edildi.")
                : FailureMessage(childRunning ? "launch" : "download");
        }
        finally
        {
            RemoveDownload(file, directory);
            pending.Dispose();
            pending = null;
            childRunning = false;
            cancel.Enabled = install.Enabled = language.Enabled = token.Enabled = true;
        }
        if (installed)
            Close();
    }

    private string FailureMessage(string reason)
    {
        switch (reason)
        {
            case "access":
                return Phrase("GitHub denied access or no stable release is published. Check the token and repository access.",
                    "GitHub erişimi reddetti veya yayımlanmış kararlı sürüm yok. Anahtarı ve depo erişimini kontrol edin.");
            case "asset":
                return Phrase("The latest release has no verifiable Windows x64 installer.",
                    "En güncel sürümde doğrulanabilir bir Windows x64 kurulum dosyası yok.");
            case "integrity":
                return Phrase("The installer failed the SHA-256 or size check. Retry the download.",
                    "Kurulum dosyası SHA-256 veya boyut kontrolünü geçemedi. İndirmeyi yeniden deneyin.");
            case "launch":
                return Phrase("Windows could not open the downloaded installer.", "Windows indirilen kurulum dosyasını açamadı.");
            default:
                return Phrase("The download failed. Check your connection and free disk space, then retry.",
                    "İndirme başarısız oldu. Bağlantıyı ve boş disk alanını kontrol edip yeniden deneyin.");
        }
    }

    private static void RemoveDownload(string file, string directory)
    {
        try
        {
            if (file != null)
                File.Delete(file);
            if (directory != null)
                Directory.Delete(directory);
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }
}
