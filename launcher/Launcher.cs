using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Windows.Forms;

[assembly: AssemblyTitle("Caro-Kann")]
[assembly: AssemblyDescription("Caro-Kann IDE")]
[assembly: AssemblyProduct("Caro-Kann")]
[assembly: AssemblyVersion("0.1.1.0")]
[assembly: AssemblyFileVersion("0.1.1.0")]

internal static class Launcher
{
    [STAThread]
    private static int Main(string[] args)
    {
        try
        {
            string home = AppDomain.CurrentDomain.BaseDirectory;
            bool console = Environment.GetEnvironmentVariable("CARO_KANN_CONSOLE") == "1";
            var arguments = new StringBuilder();
            Append(arguments, "-Didea.home.path=" + home.TrimEnd(Path.DirectorySeparatorChar));
            string profile = Environment.GetEnvironmentVariable("CARO_KANN_PROFILE");
            if (!String.IsNullOrWhiteSpace(profile))
            {
                string root = Path.GetFullPath(profile);
                Append(arguments, "-Didea.config.path=" + Path.Combine(root, "config"));
                Append(arguments, "-Didea.plugins.path=" + Path.Combine(root, "plugins"));
                Append(arguments, "-Didea.system.path=" + Path.Combine(root, "system"));
                Append(arguments, "-Didea.log.path=" + Path.Combine(root, "log"));
            }
            Append(arguments, "@bin/caro-kann.args");
            foreach (string arg in args)
            {
                Append(arguments, arg);
            }
            var start = new ProcessStartInfo
            {
                FileName = Path.Combine(home, "jbr", "bin", console ? "java.exe" : "javaw.exe"),
                Arguments = arguments.ToString(),
                WorkingDirectory = home,
                UseShellExecute = false
            };
            // Setup checks for this mutex while the installed IDE's runtime is active.
            using (Mutex applicationInUse = File.Exists(Path.Combine(home, "Caro-Kann.installed"))
                ? new Mutex(false, "CaroKann.Standalone.Installation.Active")
                : null)
            using (Process process = Process.Start(start))
            {
                process.WaitForExit();
                return process.ExitCode;
            }
        }
        catch (Exception error)
        {
            MessageBox.Show(error.Message, "Caro-Kann could not start", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }

    private static void Append(StringBuilder commandLine, string argument)
    {
        if (commandLine.Length > 0) commandLine.Append(' ');
        commandLine.Append('"');
        int slashes = 0;
        foreach (char character in argument)
        {
            if (character == '\\')
            {
                slashes++;
                continue;
            }
            commandLine.Append('\\', character == '"' ? 2 * slashes + 1 : slashes);
            commandLine.Append(character);
            slashes = 0;
        }
        commandLine.Append('\\', 2 * slashes);
        commandLine.Append('"');
    }
}
