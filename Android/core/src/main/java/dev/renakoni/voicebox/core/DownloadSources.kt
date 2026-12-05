package dev.renakoni.voicebox.core

object DownloadSources {
    const val cnbReleases = "https://cnb.cool/Renakoni/VoiceBag/-/releases"
    const val cnbIndex = "https://cnb.cool/Renakoni/VoiceBag/-/git/raw/downloads"
    private const val legacyReleases = "https://github.com/Renakoni/Voicebox/releases"
    private const val genie = "https://huggingface.co/High-Logic/Genie/resolve/52b17272e0b7032415e85ad37b551db2386b1810/"
    private const val gpt = "https://huggingface.co/lj1995/GPT-SoVITS/resolve/8f8857563c040d542de108a2c18b0425abd6c9c5/"
    private const val dictionary = "https://github.com/r9y9/open_jtalk/releases/download/v1.11.1/open_jtalk_dic_utf_8-1.11.tar.gz"
    private const val azurLane = "https://huggingface.co/Moear/AzurLane-GPT-SoVITS-v2ProPlus/resolve/f7bd0f4a0067bea12f456b39b816bb98ed187245/"

    internal fun githubUrl(url: String) = when {
        url.startsWith("$legacyReleases/download/") -> GitHubReleases.releasesUrl + url.removePrefix(legacyReleases)
        url.startsWith("$cnbReleases/download/") -> GitHubReleases.releasesUrl + url.removePrefix(cnbReleases)
        else -> url
    }

    internal fun isGitHubReleaseAsset(url: String) = url.startsWith("${GitHubReleases.releasesUrl}/download/")

    internal fun candidates(urls: List<String>): List<String> = buildSet {
        for (original in urls) {
            val url = githubUrl(original)
            add(url)
            when {
                isGitHubReleaseAsset(url) ->
                    add(cnbReleases + url.removePrefix(GitHubReleases.releasesUrl))
                url.startsWith(azurLane) ->
                    add("$cnbReleases/download/community-azurlane-v1/${url.substringAfterLast('/')}")
                url.startsWith(genie) || url.startsWith(gpt) || url == dictionary -> {
                    val name = when (url) {
                        "${gpt}gsv-v4-pretrained/vocoder.pth" -> "v4-vocoder.pth"
                        "${gpt}gsv-v5-pretrained/vocoder.pth" -> "v5-vocoder.pth"
                        else -> url.substringAfterLast('/')
                    }
                    add("$cnbReleases/download/gptsovits-models-v1/$name")
                }
            }
        }
    }.toList()
}
