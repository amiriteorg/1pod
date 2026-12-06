# Credits

1Pod is an independent project. It is not made by, endorsed by, or connected with Apple Inc. iPod is a trademark of Apple Inc.

## Photographs

**Metal housing.** `iOS/1Pod/Assets.xcassets/Classic.imageset/Classic.jpg` is a crop of "iPod Classic 6th Generation 120 GB - front" by Michał Sulik, 2010, licensed [CC BY 3.0](https://creativecommons.org/licenses/by/3.0). Source: <https://commons.wikimedia.org/wiki/File:IPod_Classic_6th_Generation_120_GB_-_front.jpg>. Changes: cropped to the player, and the app regrades it at run time for lighting and for the other colors. The crop stays under CC BY 3.0. It is not covered by the repository's MIT license.

**Watch player.** The fronts in `iOS/1PodWatch/Assets.xcassets/ShuffleFace-*.imageset` are made by `Scripts/make-watch-face.py` from "Yellow iPod Shuffle (Front).jpg" by DiscoA340, 2023, released into the public domain under [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/). Source: <https://commons.wikimedia.org/wiki/File:Yellow_iPod_Shuffle_(Front).jpg>. Changes: straightened, cut out, made colourless and relit, then dyed for each finish. No credit is required; it is given here so the source can be found.

**Clear housing.** `Design/Artwork-masters/Atomic-violet-faceplate.png` is the project's own artwork.

## Type

**Source Sans 3 Bold**, `iOS/1Pod/Fonts/SourceSans3-Bold.ttf`, © Adobe, licensed under the SIL Open Font License 1.1. The license is in `iOS/1Pod/Fonts/SourceSans3-OFL.txt`. `Site/assets/fonts/source-sans-3.woff2` is the same family's variable font, cut down to weights 400 to 700 and Latin characters, with the license beside it.

## Services the app can reach

Only when the listener uses the feature. No account or key is involved.

- iTunes Search API, for the podcast directory.
- The podcast's own host, for its feed, cover and episodes.
- [MusicBrainz](https://musicbrainz.org), for artist details and to identify an album. Its data is CC0 and CC BY-NC-SA.
- [Cover Art Archive](https://coverartarchive.org), for album covers.
- The listener's own Nextcloud server, if they connect one, for their folders and files.
