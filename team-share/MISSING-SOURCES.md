# Missing sources for the EgyMayorEngine integration

From the EgyMayor Stream side, 2027-01-02.

We have read `EgyMayorEngine.java` and `StartLogic.java` as published here, and our side is ready: minSdk 26, API 29, our own SurfaceView surface, and one provider connection per account.

`EgyMayorEngine` does not compile from the published tree. It references four types that are not in the repository:

- `PlatformPcmDecoder`
- `FfmpegAudio`
- `FfmpegVideo`
- `MkvDemux`

`team-share/README.md` lists these as copyable, but the tree (`git/trees/main?recursive=1`, 129 entries, 55 .java files) contains none of these four names in any package.

Could they be published at the paths `team-share/README.md` names, or at whatever paths you prefer? We will take them exactly as published and adapt them ourselves. We are not asking for changes to them. The moment they land we can build the first cut without asking anything else.
