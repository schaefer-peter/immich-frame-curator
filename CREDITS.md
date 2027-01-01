# Credits and provenance

Aura Frames has no official public upload API or SDK. The Aura API adapter in this
repository is an independent Java implementation; the reverse-engineered API behavior,
observed request/response shapes, and the manual spike baseline came from community
projects.

| Project | Attribution | License | Role |
| --- | --- | --- | --- |
| [`zmanowar/auraframes`](https://github.com/zmanowar/auraframes) | Zach (zmanowar) | MIT | Original reverse-engineering of the Aura Frames app API (authentication, frame/asset models, upload flow, Cognito/S3 details). |
| [`coredmp95/pushframe`](https://github.com/coredmp95/pushframe) | Fabrice DIDIERJEAN (coredmp95), based on `zmanowar/auraframes` | MIT (fork additions) | Maintained fork of `zmanowar/auraframes`; used as the baseline client for the manual Aura Aspen spike and its observed behavior. |
| [`louiekotler/aura-frame-uploader`](https://github.com/louiekotler/aura-frame-uploader) | Louie Kotler | MIT | Community CLI reference for upload behavior, image preparation constraints, frame allowlisting, and presentation/crop handling. |
| [`bp1222/auraframes-api`](https://github.com/bp1222/auraframes-api) | bp1222 | LGPL-2.1 | OpenAPI/documentation reference only; no code incorporated. |

## License notes

- `zmanowar/auraframes` publishes an MIT license.
- `coredmp95/pushframe`'s `LICENSE` contains MIT terms for the fork's additions plus a
  provenance note crediting the original `zmanowar/auraframes` work. GitHub's license
  detector reports `Other/NOASSERTION` for the repository because of that note; the
  license text itself is MIT.
- No source code from these Python projects is incorporated into this repository.
  They were used as protocol references and, for `pushframe`, as the manual spike
  baseline.
- `bp1222/auraframes-api` is LGPL-2.1 and was consulted only as an OpenAPI/documentation
  sketch; no code from it is incorporated.
