# Third-Party Notices

This repository's original source code is licensed under the **PolyForm
Noncommercial License 1.0.0** ([LICENSE](LICENSE)). Third-party datasets and
components listed below remain under their respective licenses without
additional restrictions imposed by the repository's source license.

## GeoNames `cities15000` Offline City Dataset

- **Path:** `apple-watch-companion/assets/weather/cities.json`
- **Notice:** `apple-watch-companion/assets/weather/NOTICE.txt`
- **Upstream Source:** [GeoNames](https://www.geonames.org/) (`cities15000`
  dump, country info, and `admin1` code tables downloaded on 2026-12-24)
- **License:** [Creative Commons Attribution 4.0 International (CC BY 4.0)](https://creativecommons.org/licenses/by/4.0/)
- **Modifications:** Filtered to place name, ASCII name, administrative region,
  country, latitude, longitude, IANA time zone, and alternate names;
  reformatted as compact JSON arrays; deterministically deduplicated by
  `(latitude, longitude)` coordinate pairs (34,298 unique cities).
- **License Separation:** `apple-watch-companion/assets/weather/cities.json` is
  third-party data licensed independently under **CC BY 4.0**. No additional
  restrictions from the repository's PolyForm Noncommercial License 1.0.0 apply
  to this dataset.
