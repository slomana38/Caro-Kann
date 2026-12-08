using System;
using System.Globalization;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Runtime.Serialization;
using System.Runtime.Serialization.Json;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

internal sealed class GitHubRelease
{
    private const string Repository = "https://api.github.com/repos/slomana38/Caro-Kann";
    private const string InstallerSuffix = "-setup-windows-x64.exe";
    private readonly HttpClient client;

    internal GitHubRelease(HttpClient client)
    {
        this.client = client;
    }

    internal async Task<Asset> LatestAsync(string token, CancellationToken cancellation)
    {
        using (HttpResponseMessage response = await SendAsync(new Uri(Repository + "/releases/latest"),
            "application/vnd.github+json", token, cancellation))
        {
            EnsureSuccess(response);
            using (cancellation.Register(response.Dispose))
                await response.Content.LoadIntoBufferAsync(4 * 1024 * 1024);
            using (Stream body = await response.Content.ReadAsStreamAsync())
            {
                var release = (Release)new DataContractJsonSerializer(typeof(Release)).ReadObject(body);
                string version = (release.Tag ?? "").TrimStart('v');
                if (!Regex.IsMatch(version, @"\A[0-9]+\.[0-9]+\.[0-9]+\z"))
                    throw new SetupFailure("asset");
                string name = "Caro-Kann-" + version + InstallerSuffix;
                Asset match = null;
                foreach (Asset asset in release.Assets ?? new Asset[0])
                {
                    if (asset.Name != name)
                        continue;
                    if (match != null || asset.Id <= 0 || asset.Size <= 0 || asset.State != "uploaded" ||
                        !Regex.IsMatch(asset.Digest ?? "", @"\Asha256:[a-fA-F0-9]{64}\z"))
                        throw new SetupFailure("asset");
                    match = asset;
                }
                if (match == null)
                    throw new SetupFailure("asset");
                return match;
            }
        }
    }

    internal async Task DownloadAsync(Asset asset, string token, string path, IProgress<int> progress,
        CancellationToken cancellation)
    {
        var uri = new Uri(Repository + "/releases/assets/" + asset.Id.ToString(CultureInfo.InvariantCulture));
        using (HttpResponseMessage apiResponse = await SendAsync(uri, "application/octet-stream", token, cancellation))
        {
            int status = (int)apiResponse.StatusCode;
            if (status >= 300 && status < 400)
            {
                Uri location = apiResponse.Headers.Location;
                if (location == null || !location.IsAbsoluteUri || location.Scheme != Uri.UriSchemeHttps ||
                    !location.IsDefaultPort || location.UserInfo.Length != 0 ||
                    (location.Host != "release-assets.githubusercontent.com" &&
                     location.Host != "objects.githubusercontent.com"))
                    throw new SetupFailure("download");
                using (HttpResponseMessage response = await SendAsync(location, "application/octet-stream", "", cancellation))
                    await WriteVerifiedAsync(response, asset, path, progress, cancellation);
                return;
            }
            await WriteVerifiedAsync(apiResponse, asset, path, progress, cancellation);
        }
    }

    private async Task<HttpResponseMessage> SendAsync(Uri uri, string accept, string token, CancellationToken cancellation)
    {
        using (var request = new HttpRequestMessage(HttpMethod.Get, uri))
        {
            request.Headers.UserAgent.ParseAdd("Caro-Kann-Setup/1.0");
            request.Headers.Accept.ParseAdd(accept);
            if (uri.Host == "api.github.com")
            {
                request.Headers.Add("X-GitHub-Api-Version", "2022-11-28");
                if (!String.IsNullOrWhiteSpace(token))
                    request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
            }
            return await client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, cancellation);
        }
    }

    private static async Task WriteVerifiedAsync(HttpResponseMessage response, Asset asset, string path,
        IProgress<int> progress, CancellationToken cancellation)
    {
        EnsureSuccess(response);
        if (response.Content.Headers.ContentLength.HasValue && response.Content.Headers.ContentLength != asset.Size)
            throw new SetupFailure("integrity");
        using (cancellation.Register(response.Dispose))
        using (Stream input = await response.Content.ReadAsStreamAsync())
        using (var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None, 131072, true))
        using (SHA256 sha = SHA256.Create())
        {
            var buffer = new byte[131072];
            long total = 0;
            int previousPercent = -1;
            int read;
            while ((read = await input.ReadAsync(buffer, 0, buffer.Length, cancellation)) != 0)
            {
                total += read;
                if (total > asset.Size)
                    throw new SetupFailure("integrity");
                sha.TransformBlock(buffer, 0, read, buffer, 0);
                await output.WriteAsync(buffer, 0, read, cancellation);
                int percent = (int)(100.0 * total / asset.Size);
                if (percent != previousPercent)
                    progress.Report(percent);
                previousPercent = percent;
            }
            sha.TransformFinalBlock(buffer, 0, 0);
            string digest = "sha256:" + BitConverter.ToString(sha.Hash).Replace("-", "");
            if (total != asset.Size || !String.Equals(asset.Digest, digest, StringComparison.OrdinalIgnoreCase))
                throw new SetupFailure("integrity");
        }
    }

    private static void EnsureSuccess(HttpResponseMessage response)
    {
        if (response.StatusCode == HttpStatusCode.Unauthorized || response.StatusCode == HttpStatusCode.Forbidden ||
            response.StatusCode == HttpStatusCode.NotFound)
            throw new SetupFailure("access");
        if (!response.IsSuccessStatusCode)
            throw new SetupFailure("download");
    }

    [DataContract]
    private sealed class Release
    {
        [DataMember(Name = "tag_name")] public string Tag { get; set; }
        [DataMember(Name = "assets")] public Asset[] Assets { get; set; }
    }

    [DataContract]
    internal sealed class Asset
    {
        [DataMember(Name = "id")] public long Id { get; set; }
        [DataMember(Name = "name")] public string Name { get; set; }
        [DataMember(Name = "size")] public long Size { get; set; }
        [DataMember(Name = "state")] public string State { get; set; }
        [DataMember(Name = "digest")] public string Digest { get; set; }
    }
}

internal sealed class SetupFailure : Exception
{
    internal SetupFailure(string reason) : base(reason) { }
}
