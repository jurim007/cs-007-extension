 huh# 007

Independent CloudStream plugins for Albanian-language movies and series, and English-language anime.

## Providers

- **CineShqip** - movie and series catalog/search, episode playback, and alternate video servers
- **FilmaOn** - movie and series catalog/search, episode playback, and alternate DooPlayer servers
- **AniKage** - English anime catalog, search, and episodes
- **AnimeKai** - English anime catalog and search with sub and dub player options

## Changing a provider domain

Edit `CineShqip/domain.txt`, `FilmaOn/domain.txt`, `AniKage/domain.txt`, or `AnimeKai/domain.txt`. Put the full HTTPS origin on one line (for example, `https://www.cineshqip.com`) and push the change to `main`. AniKage and AnimeKai version 1 and CineShqip and FilmaOn version 4 and later read that file directly from GitHub when the provider is used. Each running provider checks again after 15 minutes. If the file is unreachable or invalid, it uses its last valid domain for that session, or the domain packaged with the plugin, and retries after one minute.

For AniKage, use the catalog origin embedded by the AniKage landing page.

A domain change assumes the new site uses the same catalog and player structure.

## Requirements

- Android SDK
- JDK 17

## Build

```bash
ANDROID_HOME="$HOME/Android/Sdk" ANDROID_SDK_ROOT="$HOME/Android/Sdk" \
  ./gradlew :CineShqip:make :FilmaOn:make :AniKage:make :AnimeKai:make makePluginsJson
```

The plugins are generated separately:

- `CineShqip/build/CineShqip.cs3`
- `FilmaOn/build/FilmaOn.cs3`
- `AniKage/build/AniKage.cs3`
- `AnimeKai/build/AnimeKai.cs3`

## Add the repository to CloudStream

Add this repository URL in CloudStream:

`https://raw.githubusercontent.com/jurim007/cs-007-extension/builds/repo.json`

## CI

The GitHub Actions workflow builds all plugin modules and publishes generated `.cs3` artifacts and `plugins.json`.

## License

Public domain, unless otherwise noted.
