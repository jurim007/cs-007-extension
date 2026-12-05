 # 007

Independent CloudStream plugins for Albanian-language movies and series, English-language movies and series, and anime.

## Providers

- **CineShqip** - movie and series catalog/search, episode playback, and alternate video servers
- **FilmaOn** - movie and series catalog/search, episode playback, and alternate DooPlayer servers
- **AnimeNova** - English anime catalog, search, and episodes from animenova.to
- **AniKage** - English anime from anikage.cc with subbed and dubbed episodes
- **AnimeKai** - English anime catalog and search with sub and dub player options
- **VixSrc** - independent movie and series playback with Cinemeta descriptions, cast, trailers and episode guides. Availability and resolution vary by title. Change the playback origin in `VixSrc/domain.txt`.
- **FourKHDHub** - English movie and series catalog with anime excluded. Multi-audio tracks are selected in CloudStream's player; the provider does not remove any tracks or titles.

## Changing a provider domain

Edit `CineShqip/domain.txt`, `FilmaOn/domain.txt`, `AnimeNova/domain.txt`, `AniKage/domain.txt`, or `AnimeKai/domain.txt`. Put the full HTTPS origin on one line (for example, `https://www.cineshqip.com`) and push the change to `main`. The current providers read that file directly from GitHub when the provider is used. Each running provider checks again after 15 minutes. If the file is unreachable or invalid, it uses its last valid domain for that session, or the domain packaged with the plugin, and retries after one minute.

If you previously used AniKage version 1, install AnimeNova to keep using the same catalog. Updating AniKage to version 2 switches it to anikage.cc.

A domain change assumes the new site uses the same catalog and player structure.

## Requirements

- Android SDK
- JDK 17

## Build

```bash
ANDROID_HOME="$HOME/Android/Sdk" ANDROID_SDK_ROOT="$HOME/Android/Sdk" \
  ./gradlew :CineShqip:make :FilmaOn:make :AnimeNova:make :AniKage:make :AnimeKai:make :VixSrc:make :FourKHDHub:make makePluginsJson
```

The plugins are generated separately:

- `CineShqip/build/CineShqip.cs3`
- `FilmaOn/build/FilmaOn.cs3`
- `AnimeNova/build/AnimeNova.cs3`
- `AniKage/build/AniKage.cs3`
- `AnimeKai/build/AnimeKai.cs3`
- `VixSrc/build/VixSrc.cs3`
- `FourKHDHub/build/FourKHDHub.cs3`

## Add the repository to CloudStream

Add this repository URL in CloudStream:

`https://raw.githubusercontent.com/jurim007/cs-007-extension/builds/repo.json`

## CI

The GitHub Actions workflow builds all plugin modules and publishes generated `.cs3` artifacts and `plugins.json`.

## License

Public domain, unless otherwise noted.
