import Foundation
import PixelPlayerKit

/// Checks of the Sonos part of the kit. The pure checks run whenever this is called; the live ones run against the fake
/// household (tools/sonos-test/fake_sonos.py on 127.0.0.1:1400 to 1402) only when PP_FAKE_SONOS is set. Set
/// PP_FAKE_SONOS_LOG to the fake's log file to also check what went over the wire, and PP_FAKE_SONOS_STALL to the fake's
/// FAKE_SONOS_STALL file to check the stalled speaker (takes about 20 s). Nothing here sends SSDP or talks to anything
/// but 127.0.0.1: there may be real speakers on the network.
func sonosChecks() async {
    sonosPureChecks()
    if ProcessInfo.processInfo.environment["PP_FAKE_SONOS"] != nil {
        // A fake on other ports (PP_FAKE_SONOS_BASE) runs only the Spotify part: the rest expects 1400.
        if fakeBase == 1400 {
            // A fake that stops when its loaded next song goes (FAKE_SONOS_PREFETCH) runs only the edits near a song's end.
            if ProcessInfo.processInfo.environment["PP_FAKE_SONOS_PREFETCH"] != nil { await sonosLateEditChecks(); return }
            await sonosLiveChecks()
        }
        await sonosSpotifyLiveChecks()
    }
}

/// A Spotify song between two of the server's, as on the phone: the speaker gets it as a Spotify item in the same queue.
private func sonosSpotifyLiveChecks() async {
    let soap = SonosSoapClient()
    let hosts = (0..<3).map { "127.0.0.1:\(fakeBase + $0)" }
    let discovery = SonosDiscovery(manualHosts: hosts, allowSSDP: false, soap: soap)
    let player = SonosVirtualPlayer()
    let settings = SonosAddressSettings(loginAddress: "http://127.0.0.1:4533")
    let controller = SonosController(local: player, discovery: discovery, settings: settings, soap: soap)
    func song(_ i: Int) -> SonosTrackInput {
        SonosTrackInput(id: "local-\(i)", title: "Own \(i)", artist: "A", album: "B", durationMs: 185_000,
                        streamURL: URL(string: "http://127.0.0.1:4533/rest/stream?u=test&t=abc&s=def&id=s\(i)"), mimeType: "audio/flac")
    }
    let spotify = SonosTrackInput(id: "spotify:track:4uLU6hMCjMI75M1A2tKUQC", title: "From Spotify", artist: "C", album: "D",
                                  durationMs: 213_000, streamURL: nil, spotifyURI: "spotify:track:4uLU6hMCjMI75M1A2tKUQC")
    await player.sonosReplaceQueue([song(1), spotify, song(2)], startAt: 0, positionMs: 0, playing: false)
    guard let kitchen = await controller.refresh().first(where: { $0.coordinator.name == "Kitchen" }) else {
        check(false, "sonos spotify: Kitchen found")
        return
    }
    let connected = await controller.connect(groupID: kitchen.id)
    check(connected, "sonos spotify: connect with a Spotify song in the queue")
    let mixed = await waitForFake(base: fakeBase) { $0["Kitchen"]?.queue == ["Own 1", "Spotify song", "Own 2"] }
    check(mixed, "sonos spotify: own, Spotify, own in one speaker queue (\(await fakeState(base: fakeBase)?["Kitchen"]?.queue ?? []))")
    await controller.switchToLocal()
}

// MARK: Pure

private func sonosPureChecks() {
    sonosStepChecks()

    // Escaping and the SOAP envelope (spec 5.2)
    check(SonosSoapClient.xmlEscape("a&b<c>\"d\"'e'") == "a&amp;b&lt;c&gt;&quot;d&quot;&apos;e&apos;", "sonos: xml escape of all five")
    check(SonosService.avTransport.soapAction("Play") == "\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", "sonos: SOAPACTION with quotes")
    check(SonosService.groupRenderingControl.controlPath == "/MediaRenderer/GroupRenderingControl/Control", "sonos: GRC control path")
    check(SonosService.zoneGroupTopology.controlPath == "/ZoneGroupTopology/Control", "sonos: ZGT control path")
    let play = SonosSoapClient.envelope(service: .avTransport, action: "Play", args: [("InstanceID", "0"), ("Speed", "1")])
    check(play == "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
        + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:Play xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"
        + "<InstanceID>0</InstanceID><Speed>1</Speed></u:Play></s:Body></s:Envelope>", "sonos: Play envelope exact")

    // DIDL-Lite (spec 5.4), and its second layer of escaping on the wire
    let stream = "http://music.local:4533/rest/stream?u=a&t=b&id=s1"
    let cover = "https://covers.example.com/rest/getCoverArt?u=a&id=al-1&size=500"
    let didl = SonosTracks.didl(itemID: "pixelplay-s1", title: "Tom & Jerry", artist: "<Cat>", album: "Album \"1\"", artURI: cover,
                                uri: stream, mimeType: "audio/flac", durationMs: 185_000)
    check(didl == "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" "
        + "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">"
        + "<item id=\"pixelplay-s1\" parentID=\"pixelplay\" restricted=\"true\"><dc:title>Tom &amp; Jerry</dc:title>"
        + "<dc:creator>&lt;Cat&gt;</dc:creator><upnp:album>Album &quot;1&quot;</upnp:album>"
        + "<upnp:albumArtURI>https://covers.example.com/rest/getCoverArt?u=a&amp;id=al-1&amp;size=500</upnp:albumArtURI>"
        + "<upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo=\"http-get:*:audio/flac:*\" duration=\"0:03:05\">"
        + "http://music.local:4533/rest/stream?u=a&amp;t=b&amp;id=s1</res></item></DIDL-Lite>", "sonos: DIDL exact")
    let bare = SonosTracks.didl(itemID: "pixelplay-s2", title: "T", artist: "A", album: "B", artURI: nil, uri: "http://h/x", mimeType: "audio/mpeg", durationMs: 0)
    check(!bare.contains("albumArtURI") && !bare.contains("duration="), "sonos: DIDL leaves out a missing cover and duration")
    let add = SonosSoapClient.envelope(service: .avTransport, action: "AddURIToQueue",
                                       args: [("InstanceID", "0"), ("EnqueuedURI", stream), ("EnqueuedURIMetaData", didl),
                                              ("DesiredFirstTrackNumberEnqueued", "0"), ("EnqueueAsNext", "0")])
    check(add.contains("<EnqueuedURI>http://music.local:4533/rest/stream?u=a&amp;t=b&amp;id=s1</EnqueuedURI>"), "sonos: stream URL escaped once as argument")
    check(add.contains("u=a&amp;amp;t=b&amp;amp;id=s1"), "sonos: stream URL in DIDL escaped twice on the wire")
    // Read it back the way the fake does: two XML parses, and the res text must equal EnqueuedURI.
    let wire = try? XMLDocument(xmlString: add)
    let metaText = (try? wire?.nodes(forXPath: "//*[local-name()='EnqueuedURIMetaData']"))??.first?.stringValue
    let uriText = (try? wire?.nodes(forXPath: "//*[local-name()='EnqueuedURI']"))??.first?.stringValue
    let inner = metaText.flatMap { try? XMLDocument(xmlString: $0) }
    let resText = (try? inner?.nodes(forXPath: "//*[local-name()='res']"))??.first?.stringValue
    check(resText != nil && resText == uriText && uriText == stream, "sonos: DIDL res equals EnqueuedURI after two parses")

    // Time format
    check(SonosSoapClient.hmsToMs("0:03:41") == 221_000, "sonos: hms to ms")
    check(SonosSoapClient.hmsToMs("1:02:03.500") == 3_723_000, "sonos: hms with fraction")
    check(SonosSoapClient.hmsToMs("NOT_IMPLEMENTED") == 0 && SonosSoapClient.hmsToMs("") == 0 && SonosSoapClient.hmsToMs(nil) == 0, "sonos: bad hms is 0")
    check(SonosSoapClient.hmsToMs("99999999999999:00:00") == 0 && SonosSoapClient.hmsToMs("0:0:9223372036854775807") == 0, "sonos: absurd hms is 0, not a crash")
    check(SonosSoapClient.hmsToMs("-0:00:05") == 5_000 && SonosSoapClient.hmsToMs("10:00:00") == 36_000_000, "sonos: normal hms unchanged")
    check(SonosSoapClient.trackIndex("3") == 2 && SonosSoapClient.trackIndex(nil) == -1 && SonosSoapClient.trackIndex("NOT") == -1, "sonos: track number to index")
    check(SonosSoapClient.trackIndex("-9223372036854775808") == -1 && SonosSoapClient.trackIndex("0") == -1, "sonos: absurd track number gives -1")
    check(SonosSoapClient.volume("37") == 37 && SonosSoapClient.volume("") == nil && SonosSoapClient.volume("9223372036854775807") == 100 && SonosSoapClient.volume("-4") == 0, "sonos: volume kept to 0...100")
    check(SonosSoapClient.msToHms(221_999) == "0:03:41" && SonosSoapClient.msToHms(3_723_000) == "1:02:03" && SonosSoapClient.msToHms(-5) == "0:00:00", "sonos: ms to hms")

    // Responses and faults
    let position = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>"
        + "<u:GetPositionInfoResponse xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><Track>2</Track><RelTime>0:01:05</RelTime>"
        + "<TrackURI>http://h/rest/stream?u=a&amp;id=s2</TrackURI><TrackMetaData></TrackMetaData></u:GetPositionInfoResponse></s:Body></s:Envelope>"
    let parsed = SonosSoapClient.parseResponse(position, action: "GetPositionInfo")
    check(parsed["Track"] == "2" && parsed["RelTime"] == "0:01:05" && parsed["TrackURI"] == "http://h/rest/stream?u=a&id=s2" && parsed["TrackMetaData"] == "",
          "sonos: response children as name to text")
    let fault = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault><faultcode>s:Client</faultcode>"
        + "<faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>701</errorCode></UPnPError>"
        + "</detail></s:Fault></s:Body></s:Envelope>"
    check(SonosSoapClient.parseFaultCode(fault) == 701, "sonos: UPnP fault code")

    // Topology (spec 5.1): hidden members left out, a group led by a hidden speaker dropped, default name, sort order
    let topology = "<ZoneGroupState><ZoneGroups>"
        + "<ZoneGroup Coordinator=\"RINCON_B\" ID=\"RINCON_B:12\">"
        + "<ZoneGroupMember UUID=\"RINCON_B\" Location=\"http://kitchen.local:1400/xml/device_description.xml\" ZoneName=\"Kitchen\"/>"
        + "<ZoneGroupMember UUID=\"RINCON_A\" Location=\"http://bath.local:1400/xml/device_description.xml\" ZoneName=\"Bathroom\"></ZoneGroupMember>"
        + "<ZoneGroupMember UUID=\"RINCON_S\" Location=\"http://sub.local:1400/xml/device_description.xml\" ZoneName=\"Kitchen\" Invisible=\"1\"/>"
        + "</ZoneGroup>"
        + "<ZoneGroup Coordinator=\"RINCON_C\" ID=\"RINCON_C:3\"><ZoneGroupMember UUID=\"RINCON_C\" Location=\"http://attic.local:1400/xml/device_description.xml\" ZoneName=\"Attic\">"
        + "<Satellite UUID=\"RINCON_SAT\" Location=\"http://sat.local:1400/xml/device_description.xml\" ZoneName=\"Attic\" Invisible=\"1\"/></ZoneGroupMember></ZoneGroup>"
        + "<ZoneGroup Coordinator=\"RINCON_H\" ID=\"RINCON_H:7\">"
        + "<ZoneGroupMember UUID=\"RINCON_H\" Location=\"http://hidden.local:1400/xml/device_description.xml\" ZoneName=\"Sub\" Invisible=\"1\"/>"
        + "<ZoneGroupMember UUID=\"RINCON_V\" Location=\"http://hall.local:1400/xml/device_description.xml\" ZoneName=\"Hall\"/></ZoneGroup>"
        + "<ZoneGroup Coordinator=\"RINCON_D\" ID=\"RINCON_D:1\"><ZoneGroupMember UUID=\"RINCON_D\" Location=\"http://den.local:1400/xml/device_description.xml\" ZoneName=\"\"/></ZoneGroup>"
        + "</ZoneGroups><VanishedDevices/></ZoneGroupState>"
    let answer = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>"
        + "<u:GetZoneGroupStateResponse xmlns:u=\"urn:schemas-upnp-org:service:ZoneGroupTopology:1\"><ZoneGroupState>"
        + SonosSoapClient.xmlEscape(topology) + "</ZoneGroupState></u:GetZoneGroupStateResponse></s:Body></s:Envelope>"
    let groups = SonosDiscovery.parseZoneGroupState(SonosSoapClient.parseResponse(answer, action: "GetZoneGroupState")["ZoneGroupState"] ?? "")
    check(groups.map(\.displayName) == ["Attic", "Kitchen + Bathroom", "Sonos"], "sonos: topology groups, hidden left out, sorted")
    if let kitchen = groups.first(where: { $0.coordinatorUUID == "RINCON_B" }) {
        check(kitchen.id == "RINCON_B:12" && kitchen.coordinator.host == "kitchen.local:1400" && kitchen.members.map(\.uuid) == ["RINCON_B", "RINCON_A"],
              "sonos: topology members coordinator first")
        check(kitchen.shortName == "Kitchen +1" && kitchen.queueURI == "x-rincon-queue:RINCON_B#0", "sonos: short name and queue URI")
    } else { check(false, "sonos: topology has the kitchen group") }
    check(!groups.contains { $0.members.contains { $0.name == "Hall" } }, "sonos: group led by a hidden speaker is dropped")

    // Discovery helpers, without sending anything
    check(SonosDiscovery.ssdpMessage == "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n",
          "sonos: M-SEARCH text")
    let ssdpAnswer = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age = 1800\r\nlocation: http://kitchen.local:1400/xml/device_description.xml\r\nST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n"
    check(SonosDiscovery.parseLocationHost(ssdpAnswer) == "kitchen.local:1400", "sonos: host from LOCATION header")
    check(SonosDiscovery.parseModelName("<root><device><modelName>Sonos Era 300</modelName></device></root>") == "Era 300", "sonos: model name without Sonos")
    check(SonosDiscovery.hosts(fromList: "127.0.0.1:1400\n\n  127.0.0.1:1401 \n") == ["127.0.0.1:1400", "127.0.0.1:1401"], "sonos: manual host list")
    if let json = try? JSONEncoder().encode(groups.first), let text = String(data: json, encoding: .utf8) {
        check(text.contains("\"coordinator\":\"RINCON_C\""), "sonos: group JSON uses the Android keys")
    } else { check(false, "sonos: group encodes") }

    // Addresses (spec 5.4)
    check(SonosAddresses.rebase("http://h:4533/rest/stream?id=1", loginBase: "http://h:4533", homeBase: "http://home:4533") == "http://home:4533/rest/stream?id=1", "sonos: rebase swaps the login base")
    check(SonosAddresses.rebase("http://h:45330/rest/stream?id=1", loginBase: "http://h:4533", homeBase: "http://home:4533") == "http://h:45330/rest/stream?id=1", "sonos: rebase needs the slash after the base")
    check(SonosAddresses.normalize("  Music.Local:4533/ ") == "http://music.local:4533", "sonos: normalize adds http and drops the slash")
    check(SonosAddresses.normalize("HTTPS://Example.com:443/") == "https://example.com", "sonos: normalize drops the default port")
    check(SonosAddresses.normalize("http://music.local/navidrome/") == "http://music.local/navidrome", "sonos: normalize keeps a path")
    check(SonosAddresses.normalize("") == nil && SonosAddresses.normalize(":4533") == nil && SonosAddresses.normalize("ftp://x") == nil, "sonos: normalize refuses junk")
    check(SonosAddresses.normalizeCover("covers.example.com") == "https://covers.example.com", "sonos: cover address defaults to https")
    check(SonosAddresses.normalizeCover("http://covers.example.com") == nil && SonosAddresses.normalizeCover("") == nil, "sonos: cover address refuses http and empty")
    check(SonosAddresses.suggestHomeAddress(oldLogin: "http://navidrome.example:4533/", newLogin: "https://music.example.com") == "http://navidrome.example:4533",
          "sonos: from the home server to https keeps the home server for the speakers")
    check(SonosAddresses.suggestHomeAddress(oldLogin: "navidrome.example:4533", newLogin: "https://music.example.com") == "http://navidrome.example:4533",
          "sonos: an old login typed without http counts too")
    check(SonosAddresses.suggestHomeAddress(oldLogin: nil, newLogin: "https://music.example.com") == nil
          && SonosAddresses.suggestHomeAddress(oldLogin: "http://navidrome.example:4533", newLogin: "http://other.example:4533") == nil
          && SonosAddresses.suggestHomeAddress(oldLogin: "https://old.example.com", newLogin: "https://music.example.com") == nil
          && SonosAddresses.suggestHomeAddress(oldLogin: "http://box.tail1234.ts.net:4533", newLogin: "https://music.example.com") == nil
          && SonosAddresses.suggestHomeAddress(oldLogin: "http://music.example.com", newLogin: "https://music.example.com") == nil,
          "sonos: no home address from a first login, http to http, https to https, Tailscale, or the same host")
    check(SonosAddresses.suggestCoverAddress(login: "https://music.example.com/") == "https://music.example.com", "sonos: cover suggestion from https login")
    check(SonosAddresses.suggestCoverAddress(login: "http://music.example.com") == nil && SonosAddresses.suggestCoverAddress(login: "https://box.tail1234.ts.net") == nil,
          "sonos: no cover suggestion for http or Tailscale")
    check(SonosAddresses.isTailscaleHost("100.64.0.1") && SonosAddresses.isTailscaleHost("100.127.255.255") && SonosAddresses.isTailscaleHost("box.tail1234.TS.NET"),
          "sonos: Tailscale hosts")
    check(!SonosAddresses.isTailscaleHost("100.128.0.1") && !SonosAddresses.isTailscaleHost("music.local"), "sonos: not Tailscale")
    let remote = SonosAddressSettings(loginAddress: "http://100.100.1.2:4533/", homeAddress: "music.local:4533", coverAddress: "")
    let appStream = "http://100.100.1.2:4533/rest/stream?u=a&id=s1"
    let appCover = "http://100.100.1.2:4533/rest/getCoverArt?u=a&id=al-1&size=500"
    check(SonosAddresses.streamForSonos(appStream, settings: remote) == "http://music.local:4533/rest/stream?u=a&id=s1", "sonos: stream rebased onto the home address")
    check(SonosAddresses.coverForSonos(appCover, settings: remote) == "http://music.local:4533/rest/getCoverArt?u=a&id=al-1&size=500", "sonos: cover follows the home address when empty")
    var withCover = remote
    withCover.coverAddress = "covers.example.com"
    check(SonosAddresses.coverForSonos(appCover, settings: withCover) == "https://covers.example.com/rest/getCoverArt?u=a&id=al-1&size=500", "sonos: cover rebased onto the cover address")
    let plain = SonosAddressSettings(loginAddress: "http://music.local:4533")
    check(SonosAddresses.streamForSonos("http://music.local:4533/rest/stream?id=1", settings: plain) == "http://music.local:4533/rest/stream?id=1", "sonos: no home address keeps the URL")
    check(SonosAddresses.sourceProblem(SonosAddressSettings()) == .notLoggedIn, "sonos: not logged in")
    check(SonosAddresses.sourceProblem(SonosAddressSettings(loginAddress: "http://100.100.1.2:4533")) == .tailscaleAddress, "sonos: Tailscale login without home address")
    check(SonosAddresses.sourceProblem(remote) == nil, "sonos: Tailscale login with home address is fine")

    // Tracks
    let input = SonosTrackInput(id: "local-7", title: "T & U", artist: "A", album: "B", durationMs: 61_000,
                                streamURL: URL(string: appStream), coverURL: URL(string: appCover), mimeType: "audio/flac")
    if let track = SonosTracks.queued(input, settings: withCover) {
        check(track.mediaID == "local-7" && track.uri == "http://music.local:4533/rest/stream?u=a&id=s1", "sonos: queued track uses the speaker address")
        check(track.metadata.contains("id=\"pixelplay-s1\"") && track.metadata.contains("audio/flac") && track.metadata.contains("duration=\"0:01:01\""), "sonos: queued DIDL fields")
        check(track.metadata.contains(">http://music.local:4533/rest/stream?u=a&amp;id=s1</res>"), "sonos: res text is the rebased stream URL")
        check(track.metadata.contains("https://covers.example.com/rest/getCoverArt"), "sonos: queued cover on the cover address")
    } else { check(false, "sonos: queued track built") }
    var transcoded = input
    transcoded.streamURL = URL(string: appStream + "&maxBitRate=320&format=mp3")
    check(SonosTracks.queued(transcoded, settings: withCover)?.metadata.contains("http-get:*:audio/mpeg:*") == true, "sonos: transcoded stream is audio/mpeg")
    var missing = input
    missing.streamURL = nil
    check(SonosTracks.queued(missing, settings: withCover) == nil, "sonos: no stream URL is unplayable")
    // A Spotify song, exactly as the phone queues it (tried on Mark's speakers on 2026-11-07).
    var spotify = missing
    spotify.spotifyURI = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
    if let track = SonosTracks.queued(spotify, settings: withCover) {
        check(track.uri == "spotify%3atrack%3a4uLU6hMCjMI75M1A2tKUQC" && track.mediaID == "local-7", "sonos: Spotify song URI")
        check(track.metadata == "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" "
            + "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">"
            + "<item id=\"00032020spotify%3atrack%3a4uLU6hMCjMI75M1A2tKUQC\" parentID=\"-1\" restricted=\"true\"><dc:title></dc:title>"
            + "<upnp:class>object.item.audioItem.musicTrack</upnp:class><desc id=\"cdudn\" nameSpace=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">"
            + "SA_RINCON2311_X_#Svc2311-0-Token</desc></item></DIDL-Lite>", "sonos: Spotify DIDL exactly as the phone's")
        check(SonosTracks.isSpotify(track.uri) && !SonosTracks.isSpotify(appStream), "sonos: Spotify URI recognised")
    } else { check(false, "sonos: Spotify song queued") }
    spotify.spotifyURI = "spotify:track:bad id"
    check(SonosTracks.queued(spotify, settings: withCover) == nil, "sonos: a broken Spotify id is not queued")
    check(SonosTracks.mimeType(suffix: "FLAC") == "audio/flac" && SonosTracks.mimeType(suffix: "alac") == "audio/mp4" && SonosTracks.mimeType(suffix: "xyz") == "audio/mpeg",
          "sonos: MIME by suffix")
    check(SonosTracks.needsTranscode(suffix: "flac", sampleRate: 96_000) && SonosTracks.needsTranscode(suffix: "opus", sampleRate: 48_000)
          && !SonosTracks.needsTranscode(suffix: "flac", sampleRate: 48_000), "sonos: transcode rule")
    check(SonosTracks.sameStream("http://h/rest/stream?u=a&id=s2&t=x", "http://other/rest/stream?id=s2&u=b"), "sonos: same stream by id")
    check(!SonosTracks.sameStream("http://h/rest/stream?id=s2", "http://h/rest/stream?id=s3"), "sonos: other id is another stream")
    check(SonosTracks.sameStream("http://h/rest/stream?u=a&id=s2", "http://h/rest/stream?u=a&amp;id=s2"), "sonos: amp;id counts")
    check(SonosTracks.sameStream("http://h/rest/stream?id=s2", "") && SonosTracks.sameStream("http://h/x", "http://h/rest/stream?id=s3"), "sonos: unknown counts as same")
    check(SonosTracks.subsonicID("http://h/rest/stream?u=a&id=s%201#f") == "s 1", "sonos: id is URL-decoded")
    check(SonosTracks.subsonicID("http://h/rest/getTranscodeStream?u=a&mediaId=m1&mediaType=song&transcodeParams=x.y.z") == "m1",
          "sonos: a converted stream is known by its mediaId")
    // Songs above 48 kHz go converted to FLAC 48 kHz through Navidrome's getTranscodeDecision, never as MP3.
    let profile = (try? JSONSerialization.jsonObject(with: SonosTracks.speakerProfile)) as? [String: Any]
    let converts = (profile?["transcodingProfiles"] as? [[String: Any]])?.compactMap { $0["audioCodec"] as? String }
    check(converts == ["flac"], "sonos: speaker profile is JSON and converts only to FLAC")
    // A real ticket from Navidrome 0.64.2 (test server): exp 1795938614.
    let ticket = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJiZCI6MjQsImNoIjoxLCJleHAiOjE3OTU5Mzg2MDEsImYiOiJmbGFjIiwiaXNzIjoiTkQiLCJtaWQiOiI1NjdlMkVUa3gyNnJKOWtKRHhldjRZIiwic3IiOjQ4MDAwLCJ1YSI6MTc5NTc2NTc1M30.eMGpGFO9UcwoQb2PC1sWgKNZRBcP0aT6wGrFn2B0bkg"
    check(SubsonicTranscodeDecision.expiry(ofTicket: ticket) == Date(timeIntervalSince1970: 1_795_938_601), "sonos: ticket expiry read from the JWT")
    check(SubsonicTranscodeDecision.expiry(ofTicket: "not-a-ticket") == nil, "sonos: unreadable ticket has no expiry")

    // Controller rules
    check(SonosController.playStateCommand(wantPlaying: true, transport: "TRANSITIONING") == nil, "sonos: TRANSITIONING counts as playing")
    check(SonosController.playStateCommand(wantPlaying: false, transport: "TRANSITIONING") == "Pause", "sonos: TRANSITIONING takes a pause")
    check(SonosController.playStateCommand(wantPlaying: true, transport: "PAUSED_PLAYBACK") == "Play" && SonosController.playStateCommand(wantPlaying: false, transport: "STOPPED") == nil,
          "sonos: play state commands")
    check(SonosController.groupVolumeTargets(["a": 30, "b": 21], groupVolume: 40) == ["a": 44, "b": 36], "sonos: group volume above the mean, towards 100 together")
    check(SonosController.groupVolumeTargets(["a": 50, "b": 25], groupVolume: 74) == ["a": 79, "b": 69], "sonos: group volume 50/25 to 74")
    check(SonosController.groupVolumeTargets(["a": 50, "b": 25], groupVolume: 20) == ["a": 27, "b": 13], "sonos: group volume below the mean, towards 0 together")
    check(SonosController.groupVolumeTargets(["a": 50, "b": 25], groupVolume: 100) == ["a": 100, "b": 100], "sonos: group volume 100 is all 100")
    check(SonosController.groupVolumeTargets(["a": 50, "b": 25], groupVolume: 0) == ["a": 0, "b": 0], "sonos: group volume 0 is all 0")
    check(SonosController.groupVolumeTargets(["a": 90, "b": 10], groupVolume: 80) == ["a": 96, "b": 64], "sonos: group volume 90/10 to 80")
    check(SonosController.groupVolumeTargets(["a": 0, "b": 0], groupVolume: 25) == ["a": 25, "b": 25], "sonos: silent rooms move together")
    check(SonosController.nearestIndex(of: "a", in: ["a", "b", "a", "c", "a"], around: 3) == 2 && SonosController.nearestIndex(of: "z", in: ["a"], around: 0) == -1,
          "sonos: nearest index")
    var estimate = SonosSpeakerOffsetEstimate()
    var answerMs: Int?
    for k in 0..<12 {
        let local = 10_000 + k * SonosTiming.pollInterval
        if let value = estimate.add(speakerWholeSecondsMs: (local + 300) / 1000 * 1000, localMs: local) { answerMs = value }
    }
    check(answerMs.map { abs($0 - 300) <= 200 } == true, "sonos: offset estimate finds the speaker lead")
}

// MARK: Live, against the fake household

private struct FakeSpeaker: Decodable {
    var coordinator: String
    var volume: Int
    var state: String
    var track: Int
    var pos: Double
    var mode: String
    var uri: String
    var cover: String?
    var queue: [String]
}

private final class SonosEventLog: @unchecked Sendable {
    private let lock = NSLock()
    private var events: [SonosEvent] = []

    func add(_ event: SonosEvent) {
        lock.lock()
        events.append(event)
        lock.unlock()
    }

    var messages: [SonosMessage] {
        lock.lock()
        defer { lock.unlock() }
        return events.compactMap { if case .message(let message) = $0 { message } else { nil } }
    }
}

private let fakeHosts = ["127.0.0.1:1400", "127.0.0.1:1401", "127.0.0.1:1402"]
/// What a group plays, read from the three answers of the coordinator (made-up songs).
func sonosNowPlayingChecks() {
    let didl = #"<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:r="urn:schemas-rinconnetworks-com:metadata-1-0/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"><item id="-1" parentID="-1"><dc:title>Night &amp; Day Signal</dc:title><dc:creator>Kestrel Bay</dc:creator><upnp:album>Midnight Arcade</upnp:album><upnp:albumArtURI>/getaa?s=1&amp;u=x-sonos-http%3a1.mp3</upnp:albumArtURI></item></DIDL-Lite>"#
    let queue = SonosNowPlaying.parse(transport: ["CurrentTransportState": "PLAYING"],
                                      position: ["TrackMetaData": didl, "TrackDuration": "0:03:34", "RelTime": "0:01:02", "TrackURI": "x-file-cifs://a.flac"],
                                      media: ["CurrentURI": "x-rincon-queue:RINCON_X#0"], host: "192.168.1.20:1400")
    check(queue?.state == .playing && queue?.source == .queue && queue?.title == "Night & Day Signal" && queue?.artist == "Kestrel Bay"
          && queue?.album == "Midnight Arcade", "now playing: title, artist and album from the escaped DIDL")
    check(queue?.artURL?.absoluteString == "http://192.168.1.20:1400/getaa?s=1&u=x-sonos-http%3a1.mp3", "now playing: a cover on the speaker made absolute")
    check(queue?.durationMs == 214_000 && queue?.positionMs == 62_000, "now playing: length and position")
    check(queue?.line == "Night & Day Signal · Kestrel Bay", "now playing: the line under the room")

    let radioDIDL = #"<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:r="urn:schemas-rinconnetworks-com:metadata-1-0/"><item><dc:title>x-sonosapi-stream:s1?sid=254</dc:title><r:streamContent>Ruby Ash - Copper Moon</r:streamContent></item></DIDL-Lite>"#
    let radio = SonosNowPlaying.parse(transport: ["CurrentTransportState": "PAUSED_PLAYBACK"], position: ["TrackMetaData": radioDIDL],
                                      media: ["CurrentURI": "x-sonosapi-stream:s1?sid=254"], host: "h:1400")
    check(radio?.source == .radio && radio?.title == "Copper Moon" && radio?.artist == "Ruby Ash", "now playing: radio song from streamContent")
    check(radio?.line == "Paused · Copper Moon", "now playing: paused shows the title")

    let tv = SonosNowPlaying.parse(transport: ["CurrentTransportState": "PLAYING"], position: [:], media: ["CurrentURI": "x-sonos-htastream:RINCON_X:spdif"], host: "h:1400")
    check(tv?.source == .tv && tv?.line == "TV" && tv?.hasContent == true, "now playing: the TV, named by its source")
    let spotify = SonosNowPlaying.parse(transport: ["CurrentTransportState": "PLAYING"], position: [:], media: ["CurrentURI": "x-sonos-vli:RINCON_X:2,spotify:abc"], host: "h:1400")
    check(spotify?.source == .spotify, "now playing: Spotify Connect on the speaker")
    let idle = SonosNowPlaying.parse(transport: ["CurrentTransportState": "STOPPED"], position: ["TrackMetaData": "NOT_IMPLEMENTED"], media: [:], host: "h:1400")
    check(idle?.hasContent == false, "now playing: a stopped speaker with nothing on it is idle")
    check(SonosNowPlaying.parse(transport: [:], position: [:], media: [:], host: "h:1400") == nil, "now playing: no answer, nothing shown")
    check(SonosNowPlaying.art("javascript:alert(1)", host: "h:1400") == nil, "now playing: only http and https covers")
    check(queue?.track == 0 && queue?.trackURI == "x-file-cifs://a.flac", "now playing: no track number given, none read")
    let third = SonosNowPlaying.parse(transport: ["CurrentTransportState": "PLAYING"], position: ["Track": "3", "TrackURI": "http://nd/rest/stream?id=s3"],
                                      media: ["CurrentURI": "x-rincon-queue:RINCON_X#0"], host: "h:1400")
    check(third?.track == 3, "now playing: where the speaker is in its queue, counted from 1")

    // Keep playing this: the speaker's own queue, as another app filled it (Mark, 2026-12-06).
    let page = #"<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"><item id="Q:0/1" parentID="Q:0" restricted="true"><res protocolInfo="http-get:*:audio/flac:*" duration="0:03:20">http://navidrome.example:4533/rest/stream?id=abc123&amp;u=me&amp;t=x&amp;s=y</res><dc:title>Rock &amp; Roll Lantern</dc:title><dc:creator>Kestrel Bay</dc:creator><upnp:album>Midnight Arcade</upnp:album><upnp:albumArtURI>/getaa?s=1&amp;u=x</upnp:albumArtURI></item><item id="Q:0/2" parentID="Q:0" restricted="true"><res protocolInfo="x-file-cifs:*:audio/flac:*" duration="0:04:05">x-file-cifs://nas/music/2.flac</res><dc:title>Paper Lanterns</dc:title><dc:creator>Odile Brandt Trio</dc:creator></item></DIDL-Lite>"#
    let items = SonosQueue.parse(page, host: "192.168.1.20:1400")
    check(items.count == 2 && items[0].title == "Rock & Roll Lantern" && items[0].artist == "Kestrel Bay" && items[0].album == "Midnight Arcade",
          "speaker queue: each item's title, artist and album, escaping read")
    check(items[0].durationMs == 200_000 && items[1].durationMs == 245_000, "speaker queue: each song's length from res")
    check(items[0].artURL?.absoluteString == "http://192.168.1.20:1400/getaa?s=1&u=x" && items[1].artURL == nil, "speaker queue: covers on the speaker made absolute")
    check(items[0].streamID == "abc123" && items[1].streamID == nil, "speaker queue: a Navidrome stream names its song, a file does not")
    check(SonosQueue.parse("", host: "h") == [] && SonosQueue.parse("NOT_IMPLEMENTED", host: "h") == [], "speaker queue: nothing to read, no songs")
    let args = SonosQueue.browseArgs(start: 100)
    check(args.map(\.0) == ["ObjectID", "BrowseFlag", "Filter", "StartingIndex", "RequestedCount", "SortCriteria"]
          && args[0].1 == "Q:0" && args[3].1 == "100" && args[4].1 == "100", "speaker queue: Browse of Q:0 a page at a time")
    check(SonosService.contentDirectory.controlPath == "/MediaServer/ContentDirectory/Control"
          && SonosService.contentDirectory.soapAction("Browse") == "\"urn:schemas-upnp-org:service:ContentDirectory:1#Browse\"", "speaker queue: the ContentDirectory service")
    check(SonosPlayMode("SHUFFLE") == SonosPlayMode(shuffle: true, repeatMode: .all) && SonosPlayMode("REPEAT_ONE") == SonosPlayMode(shuffle: false, repeatMode: .one)
          && SonosPlayMode("NORMAL") == SonosPlayMode(shuffle: false, repeatMode: .off) && SonosPlayMode("X") == nil, "speaker play mode: shuffle and repeat read")

    // Moving and removing on a speaker taken over, numbered from 1 as before the change (Mark, 2026-12-06).
    let move = SonosQueueEdit.move(from: 5, before: 3).call
    check(move.action == "ReorderTracksInQueue" && move.args.map(\.0) == ["InstanceID", "StartingIndex", "NumberOfTracks", "InsertBefore", "UpdateID"]
          && move.args[1].1 == "5" && move.args[3].1 == "3", "queue edit: a move is ReorderTracksInQueue from before")
    let removal = SonosQueueEdit.remove(4).call
    check(removal.action == "RemoveTrackFromQueue" && removal.args[1].1 == "Q:0/4", "queue edit: a removal names Q:0/n")
    let clear = SonosQueueEdit.removeRange(from: 3, count: 5).call
    check(clear.action == "RemoveTrackRangeFromQueue" && clear.args[2].1 == "3" && clear.args[3].1 == "5", "queue edit: clear takes the range after the song")
    let abcd = ["a", "b", "c", "d"]
    check(SonosQueueEdit.move(from: 1, before: 3).applied(to: abcd) == ["b", "a", "c", "d"], "queue edit: moved down, before the song named")
    check(SonosQueueEdit.move(from: 4, before: 2).applied(to: abcd) == ["a", "d", "b", "c"], "queue edit: moved up")
    check(SonosQueueEdit.move(from: 2, before: 5).applied(to: abcd) == ["a", "c", "d", "b"], "queue edit: moved to the end")
    check(SonosQueueEdit.move(from: 2, before: 3).applied(to: abcd) == abcd, "queue edit: put back where it was, nothing changes")
    check(SonosQueueEdit.remove(2).applied(to: abcd) == ["a", "c", "d"] && SonosQueueEdit.removeRange(from: 3, count: 9).applied(to: abcd) == ["a", "b"],
          "queue edit: removed one, and all after one")

    // Taking over what another app changed on the speaker while the Mac plays there.
    let own1 = "http://nd.example:4533/rest/stream?u=me&t=1&s=a&id=s1", own2 = "http://nd.example:4533/rest/stream?u=me&t=2&s=b&id=s2"
    check(SonosQueue.sameSong("http://nd.example:4533/rest/stream?u=me&t=9&s=z&id=s1", own1), "adopt: the same Navidrome song with another salt")
    check(!SonosQueue.sameSong(own2, own1), "adopt: another Navidrome song is not the same")
    check(SonosQueue.sameSong("x-sonos-spotify:spotify%3atrack%3aabc?sid=9&flags=8232&sn=7", "spotify%3atrack%3aabc"), "adopt: a Spotify song wrapped in Sonos's prefix")
    let ours = ["a1", "b2", "c3", "d4"]
    let back = SonosQueue.adopt(speaker: ["a9", "c9", "b9"], ours: ours) { "x" + String($0.last!) + "?id=" + String($0.last!) }
    check(back == nil, "adopt: a song we never sent leaves it to the rebuild")
    let urls = ["u?id=1", "u?id=2", "u?id=3", "u?id=4"]
    check(SonosQueue.adopt(speaker: ["u?id=1", "u?id=3", "u?id=2"], ours: urls) { $0 } == ["u?id=1", "u?id=3", "u?id=2"], "adopt: our songs in the speaker's order, one removed")
    check(SonosQueue.adopt(speaker: ["u?id=1", "u?id=9"], ours: urls) { $0 } == nil, "adopt: an unknown song, nothing taken over")
    check(SonosQueue.adoptOrder(local: ["b", "x", "c", "d", "e"], sent: ["b", "c", "d"], speaker: ["d", "b"]) == ["d", "x", "b", nil, "e"],
          "adopt: the sent songs take the speaker's order in their places, a removed one leaves, the rest stays")

    // Keep playing this: SpotCopy's buttons on a group it took over.
    let play = SonosRemoteCommand.play.call
    check(play.service == .avTransport && play.action == "Play" && play.args.contains { $0 == ("Speed", "1") }, "keep playing: play at normal speed")
    let seek = SonosRemoteCommand.seek(ms: 62_500).call
    check(seek.action == "Seek" && seek.args.contains { $0 == ("Unit", "REL_TIME") } && seek.args.contains { $0 == ("Target", "0:01:02") },
          "keep playing: seek to a place in the song")
    check(SonosRemoteCommand.seek(ms: -5).call.args.contains { $0 == ("Target", "0:00:00") }, "keep playing: never before the start")
    let loud = SonosRemoteCommand.volume(140).call
    check(loud.service == .groupRenderingControl && loud.action == "SetGroupVolume" && loud.args.contains { $0 == ("DesiredVolume", "100") },
          "keep playing: the group's volume, at most 100")
    check(SonosRemoteCommand.next.call.action == "Next" && SonosRemoteCommand.previous.call.action == "Previous"
          && SonosRemoteCommand.pause.call.action == "Pause", "keep playing: next, previous and pause")
}

private let fakeBase = Int(ProcessInfo.processInfo.environment["PP_FAKE_SONOS_BASE"] ?? "") ?? 1400

private func fakeState(base: Int = 1400) async -> [String: FakeSpeaker]? {
    guard let url = URL(string: "http://127.0.0.1:\(base)/debug/state"),
          let (data, _) = try? await URLSession.shared.data(from: url) else { return nil }
    return try? JSONDecoder().decode([String: FakeSpeaker].self, from: data)
}

/// Polls until the condition holds (background appends, the volume flush and TRANSITIONING all take a moment).
private func waitFor(_ timeoutMs: Int = 6_000, _ condition: () async -> Bool) async -> Bool {
    let deadline = ContinuousClock.now + .milliseconds(timeoutMs)
    while ContinuousClock.now < deadline {
        if await condition() { return true }
        try? await Task.sleep(for: .milliseconds(100))
    }
    return await condition()
}

private func waitForFake(_ timeoutMs: Int = 6_000, base: Int = 1400, _ condition: @escaping ([String: FakeSpeaker]) -> Bool) async -> Bool {
    await waitFor(timeoutMs) { await fakeState(base: base).map(condition) ?? false }
}

/// The changes to the songs that follow on the speaker: carried out in order they give the wanted queue, a song that stays
/// is never gone, and there is always a song to go on with.
private func sonosStepChecks() {
    func carryOut(_ steps: [SonosQueueStep], on old: [String], to new: [String]) -> (result: [String], alwaysNext: Bool, kept: Bool) {
        var list = old, alwaysNext = true, kept = true
        let staying = old.first.map { first in new.contains(first) && Set(new).count == new.count } ?? false
        for step in steps {
            switch step {
            case let .remove(at, count): list.removeSubrange(at..<(at + count))
            case let .insert(at): list.insert(new[at], at: at)
            }
            if list.isEmpty && !old.isEmpty && !new.isEmpty { alwaysNext = false }
            if staying, let first = old.first, new.firstIndex(of: first) == 0, list.first != first { kept = false }
        }
        return (list, alwaysNext, kept)
    }
    let songs = (1...100).map { "s\($0)" }
    check(SonosQueue.steps(from: songs, to: ["new"] + songs.dropLast()) == [.remove(at: 99, count: 1), .insert(at: 0)],
          "queue steps: a song added in front is one song on, and the hundred-and-first off")
    check(SonosQueue.steps(from: songs, to: songs).isEmpty, "queue steps: nothing changed, nothing sent")
    check(SonosQueue.steps(from: ["a", "b", "c"], to: ["a", "c"]) == [.remove(at: 1, count: 1)], "queue steps: one song taken out")
    check(SonosQueue.steps(from: ["a", "b"], to: ["x", "b"]) == [.insert(at: 0), .remove(at: 1, count: 1)], "queue steps: the new next song goes on before the old one goes off")
    let shuffled = songs.sorted { $0.hashValue < $1.hashValue }
    check(SonosQueue.steps(from: songs, to: shuffled).filter { if case .remove = $0 { true } else { false } }.count == 1, "queue steps: a shuffle takes the old songs off in one go")
    check(SonosQueue.tailSteps(from: ["a", "b", "c"], to: ["a", "x", "b", "c"]) == [.remove(at: 1, count: 2), .insert(at: 1), .insert(at: 2), .insert(at: 3)],
          "queue steps: the old way for a speaker that ignores places")
    var right = true, always = true, stays = true, tail = true
    for round in 0..<4_000 {
        // Also with the same song more than once, and with nothing before or after.
        let pool = round % 2 == 0 ? 6 : 40
        let old = (0..<Int.random(in: 0...24)).map { _ in "s\(Int.random(in: 0..<pool))" }
        var new = old
        for _ in 0..<Int.random(in: 0...12) {
            switch Int.random(in: 0..<3) {
            case 0: new.insert("s\(Int.random(in: 0..<pool))", at: Int.random(in: 0...new.count))
            case 1: if !new.isEmpty { new.remove(at: Int.random(in: 0..<new.count)) }
            default: if new.count > 1 { new.insert(new.remove(at: Int.random(in: 0..<new.count)), at: Int.random(in: 0..<new.count)) }
            }
        }
        if round % 10 == 0 { new.shuffle() }
        let done = carryOut(SonosQueue.steps(from: old, to: new), on: old, to: new)
        if done.result != new { right = false }
        if !done.alwaysNext && !new.isEmpty { always = false }
        if !done.kept { stays = false }
        if carryOut(SonosQueue.tailSteps(from: old, to: new), on: old, to: new).result != new { tail = false }
    }
    check(right, "queue steps: always end at the wanted queue")
    check(always, "queue steps: never an empty queue on the way")
    check(stays, "queue steps: a next song that stays is never taken off")
    check(tail, "queue steps: the old way ends there too")
}

/// The queue changes in the last seconds of a song, on a speaker that has already loaded the next one and stops when that
/// song is taken off its queue (Mark, 2026-12-31: "soms als ik wat aan de wachtrij toevoeg, dan stopt opeens de muziek").
/// Start the fake with FAKE_SONOS_PREFETCH=12. Songs of 20 s; takes about a minute and a half.
private func sonosLateEditChecks() async {
    let soap = SonosSoapClient()
    guard await fakeState() != nil else { check(false, "sonos late: fake household answers on 127.0.0.1:1400"); return }
    let discovery = SonosDiscovery(manualHosts: fakeHosts, allowSSDP: false, soap: soap)
    let player = SonosVirtualPlayer()
    let controller = SonosController(local: player, discovery: discovery, settings: SonosAddressSettings(loginAddress: "http://127.0.0.1:4533"), soap: soap)
    let log = SonosEventLog()
    await controller.setEventHandler { log.add($0) }
    func song(_ id: String) -> SonosTrackInput {
        SonosTrackInput(id: id, title: id, artist: "A", album: "B", durationMs: 20_000,
                        streamURL: URL(string: "http://127.0.0.1:4533/rest/stream?u=test&t=abc&s=def&id=\(id)"), mimeType: "audio/flac")
    }
    /// Changes what follows the current song, as the queue of the app does.
    func upcoming(_ change: ([SonosTrackInput]) -> [SonosTrackInput]) async {
        let tracks = await player.tracks, at = await player.currentIndex
        let next = change(Array(tracks[(at + 1)...]))
        await player.sonosReplaceQueue(Array(tracks[...at]) + next, startAt: at, positionMs: await player.positionMs, playing: await player.playWhenReady)
        await controller.localQueueChanged()
    }
    func room() async -> FakeSpeaker? { await fakeState()?["Living room"] }
    /// The speaker's song by title, only while it really plays.
    func plays() async -> String? {
        guard let room = await room(), room.state == "PLAYING", room.queue.indices.contains(room.track - 1) else { return nil }
        return room.queue[room.track - 1]
    }
    func start(_ ids: [String]) async {
        await player.sonosReplaceQueue(ids.map(song), startAt: 0, positionMs: 0, playing: true)
        await controller.localItemChanged(automatic: false)
        _ = await waitFor { await room()?.queue == ids }
        _ = await waitFor { await plays() == ids[0] }
    }

    guard let living = await controller.refresh().first(where: { $0.coordinator.name == "Living room" }) else {
        check(false, "sonos late: Living room found"); return
    }
    await player.sonosReplaceQueue(["a1", "a2", "a3", "a4", "a5"].map(song), startAt: 0, positionMs: 0, playing: true)
    let connected = await controller.connect(groupID: living.id)
    check(connected, "sonos late: connect")
    _ = await waitFor { await room()?.queue.count == 5 }

    // Added with 8 s to go: the song plays on, and the new one is next.
    _ = await waitFor(20_000) { await player.positionMs >= 12_000 }
    await upcoming { [song("new")] + $0 }
    let queued = await waitForFake { $0["Living room"]?.queue == ["a1", "new", "a2", "a3", "a4", "a5"] }
    check(queued, "sonos late: the added song is next on the speaker (\(await room()?.queue ?? []))")
    let still = await plays()
    check(still == "a1", "sonos late: the song that plays goes on after adding (\(still ?? "nothing"), \(await room()?.state ?? ""))")
    let went = await waitFor(14_000) { await plays() == "new" }
    check(went, "sonos late: the added song plays after it (\(await plays() ?? "nothing"))")
    let here = await waitFor(4_000) { await player.current?.id == "new" }
    let on = await player.playWhenReady
    check(here && on, "sonos late: the app is on the added song and still plays")

    // The next song taken out with 8 s to go: this speaker stops, and the app gets it going again.
    await start(["b1", "b2", "b3"])
    _ = await waitFor(20_000) { await player.positionMs >= 12_000 }
    await upcoming { Array($0.dropFirst()) }
    let again = await waitFor(5_000) { let song = await plays(); let count = await room()?.queue.count; return song != nil && count == 2 }
    check(again, "sonos late: plays again after the loaded song was taken out (\(await room()?.state ?? ""))")
    let third = await waitFor(14_000) { await plays() == "b3" }
    let onThird = await waitFor(4_000) { await player.current?.id == "b3" }
    check(third && onThird, "sonos late: then the song that is next now (\(await plays() ?? "nothing"))")

    // Added right after the speaker went on to the next song, before the app saw it: the old song doesn't come back.
    await start(["c1", "c2", "c3"])
    _ = await waitFor(24_000) { await plays() == "c2" }
    await upcoming { $0 + [song("c4")] }
    let since = ContinuousClock.now
    try? await Task.sleep(for: .milliseconds(3_000))
    let ran = await room()?.pos ?? 0, second = await player.current?.id
    let real = Double((ContinuousClock.now - since).components.seconds)
    check(second == "c2" && ran >= real - 0.2, "sonos late: adding just after a song change leaves the new song alone (\(second ?? "none") at \(ran) s after \(real) s)")
    let four = await waitForFake { $0["Living room"]?.queue.last == "c4" }
    check(four, "sonos late: and the added song is on the speaker")

    // The end of the queue stays the end: nothing starts again by itself.
    await start(["d1"])
    let ended = await waitFor(24_000) { await room()?.state == "STOPPED" }
    let quiet = await waitFor(6_000) { await player.playWhenReady == false }
    try? await Task.sleep(for: .milliseconds(3_000))
    let stopped = await room()?.state
    check(ended && quiet && stopped == "STOPPED", "sonos late: the last song ends and it stays quiet")

    let failures = log.messages.filter { if case .failed = $0 { true } else { false } }
    check(failures.isEmpty, "sonos late: no failed commands (\(failures))")
    await controller.switchToLocal()
}

private func sonosLiveChecks() async {
    let soap = SonosSoapClient()
    guard await fakeState() != nil else {
        check(false, "sonos live: fake household answers on 127.0.0.1:1400 (start tools/sonos-test/fake_sonos.py)")
        return
    }
    let logPath = ProcessInfo.processInfo.environment["PP_FAKE_SONOS_LOG"]
    let logStart = logPath.flatMap { try? FileManager.default.attributesOfItem(atPath: $0)[.size] as? Int } ?? 0

    // A known start, whatever an earlier run left: every room on its own, volumes as the fake starts them.
    for (offset, host) in fakeHosts.enumerated() {
        if offset > 0 { _ = try? await soap.call(host, .avTransport, "BecomeCoordinatorOfStandaloneGroup", [("InstanceID", "0")]) }
        _ = try? await soap.call(host, .renderingControl, "SetVolume", [("InstanceID", "0"), ("Channel", "Master"), ("DesiredVolume", "\(20 + offset)")])
    }

    // Manual hosts only and SSDP off: nothing leaves 127.0.0.1.
    let discovery = SonosDiscovery(manualHosts: fakeHosts, allowSSDP: false, soap: soap)
    let player = SonosVirtualPlayer()
    let settings = SonosAddressSettings(loginAddress: "http://127.0.0.1:4533", coverAddress: "https://covers.example.com")
    let controller = SonosController(local: player, discovery: discovery, settings: settings, soap: soap)
    let log = SonosEventLog()
    await controller.setEventHandler { log.add($0) }

    let groups = await controller.refresh()
    check(groups.map(\.displayName) == ["Bedroom", "Kitchen", "Living room"], "sonos live: three standalone rooms from manual hosts")
    let known = await discovery.knownHosts
    check(Set(known) == Set(fakeHosts), "sonos live: member hosts remembered")
    guard let living = groups.first(where: { $0.coordinator.name == "Living room" }),
          let kitchen = groups.first(where: { $0.coordinator.name == "Kitchen" })?.coordinator else {
        check(false, "sonos live: Living room and Kitchen found")
        return
    }
    check(living.coordinator.model == "Era 300" && living.coordinator.host == "127.0.0.1:1400", "sonos live: model and host of Living room")

    let allTracks = (1...6).map { i in
        SonosTrackInput(id: "local-\(i)", title: "Song \(i) & more", artist: "Test <artist>", album: "Album \"\(i)\"", durationMs: 185_000,
                        streamURL: URL(string: "http://127.0.0.1:4533/rest/stream?u=test&t=abc&s=def&v=1.16.1&c=PixelPlayerMac&f=json&id=s\(i)"),
                        coverURL: URL(string: "http://127.0.0.1:4533/rest/getCoverArt?u=test&t=abc&s=def&id=a1&size=500"), mimeType: "audio/flac")
    }
    let tracks = Array(allTracks.prefix(4))
    await player.sonosReplaceQueue(tracks, startAt: 0, positionMs: 0, playing: false)

    // Connect: full reset, the first two songs at once and the rest in the background.
    let connected = await controller.connect(groupID: living.id)
    check(connected, "sonos live: connect")
    let filled = await waitForFake { $0["Living room"]?.queue.count == 4 }
    check(filled, "sonos live: queue mirrored with four songs")
    if let room = await fakeState()?["Living room"] {
        check(room.queue == tracks.map(\.title), "sonos live: queue titles in order")
        check(room.uri == "x-rincon-queue:RINCON_LIVING01400#0" && room.mode == "NORMAL", "sonos live: our queue with play mode NORMAL")
        check(room.cover == "https://covers.example.com", "sonos live: covers on the cover address")
        check(room.state == "STOPPED", "sonos live: a paused queue does not start")
    } else { check(false, "sonos live: state after connect") }

    // Play
    await controller.play()
    let playing = await waitForFake { $0["Living room"]?.state == "PLAYING" && $0["Living room"]?.track == 1 }
    check(playing, "sonos live: play")

    // Next goes as a track seek, never as Next
    await controller.next()
    let second = await waitForFake { $0["Living room"]?.track == 2 && $0["Living room"]?.state == "PLAYING" }
    check(second, "sonos live: next plays track 2")
    let localIndex = await player.currentIndex
    check(localIndex == 1, "sonos live: local player on the second song")

    // Position, from the speaker and as the controller follows it
    try? await Task.sleep(for: .milliseconds(2_600))
    let info = (try? await soap.call(living.coordinator.host, .avTransport, "GetPositionInfo", [("InstanceID", "0")])) ?? [:]
    let speakerMs = SonosSoapClient.hmsToMs(info["RelTime"])
    check(info["Track"] == "2" && speakerMs >= 1_000, "sonos live: position read from the speaker")
    let followed = await waitFor(3_000) {
        guard let state = await controller.session else { return false }
        return state.track == 2 && state.positionMs >= 1_000
    }
    check(followed, "sonos live: poll reports track and position")
    let localMs = await player.positionMs
    check(abs(localMs - speakerMs) < SonosTiming.driftLimit, "sonos live: local position follows the speaker")

    // A run of skips: the speaker goes quiet once, then plays the song the run ends on
    await controller.next()
    await controller.next()
    let ranTo = await waitForFake { $0["Living room"]?.track == 4 && $0["Living room"]?.state == "PLAYING" }
    check(ranTo, "sonos live: skip run ends on track 4")

    // Queue edits keep the current song and only change what follows
    let atGrow = await player.positionMs
    await player.sonosReplaceQueue(allTracks, startAt: 3, positionMs: atGrow, playing: true)
    await controller.localQueueChanged()
    let grown = await waitForFake { $0["Living room"]?.queue == allTracks.map(\.title) }
    check(grown, "sonos live: added songs appended")
    let edited = allTracks.filter { $0.id != "local-5" }
    let atTrim = await player.positionMs
    await player.sonosReplaceQueue(edited, startAt: 3, positionMs: atTrim, playing: true)
    await controller.localQueueChanged()
    let trimmed = await waitForFake { state in
        state["Living room"]?.queue == edited.map(\.title) && state["Living room"]?.track == 4 && state["Living room"]?.state == "PLAYING"
    }
    check(trimmed, "sonos live: removed song taken out without stopping the current one")

    // A skip made on the speaker (Sonos app): the local player follows it
    if let skip = URL(string: "http://127.0.0.1:1400/debug/skip") { _ = try? await URLSession.shared.data(from: skip) }
    let follows = await waitFor(8_000) { await player.current?.id == "local-6" }
    check(follows, "sonos live: local player follows a skip made on the speaker")

    // Pause
    await controller.pause()
    let paused = await waitForFake { $0["Living room"]?.state == "PAUSED_PLAYBACK" }
    check(paused, "sonos live: pause")

    // Group volume on one room goes through SetGroupVolume
    await controller.setGroupVolume(30)
    let volume = await waitForFake { $0["Living room"]?.volume == 30 }
    check(volume, "sonos live: group volume on one room")

    // Group Kitchen with Living room
    await controller.setGroupMembers(groupID: living.id, memberUUIDs: [kitchen.uuid])
    let joined = await waitForFake(3_000) { $0["Kitchen"]?.coordinator == "Living room" }
    check(joined, "sonos live: Kitchen joined Living room")
    let members = await controller.session?.group.members.map(\.name)
    check(members == ["Living room", "Kitchen"], "sonos live: session group has both rooms")

    // With both room volumes known, the group volume keeps each room's share
    let known2 = await waitFor(10_000) { await controller.session?.speakerVolumes.count == 2 }
    check(known2, "sonos live: room volumes read for the group")
    await controller.setGroupVolume(40)
    let shared = await waitForFake { $0["Living room"]?.volume == 47 && $0["Kitchen"]?.volume == 33 }
    check(shared, "sonos live: group volume spread by share")
    await controller.setSpeakerVolume(uuid: kitchen.uuid, 25)
    let single = await waitForFake { $0["Kitchen"]?.volume == 25 && $0["Living room"]?.volume == 47 }
    check(single, "sonos live: one room's volume")

    // Ungroup
    if let groupID = await controller.session?.group.id {
        await controller.ungroup(groupID: groupID)
    }
    let alone = await waitForFake(3_000) { $0["Kitchen"]?.coordinator == "Kitchen" }
    check(alone, "sonos live: Kitchen on its own again")
    let after = await controller.session?.group.members.count
    check(after == 1, "sonos live: session group back to one room")

    // Another source takes the speaker: the session ends and the local player pauses
    await controller.play()
    let resumed = await waitForFake { $0["Living room"]?.state == "PLAYING" }
    check(resumed, "sonos live: plays again before the takeover")
    if let takeover = URL(string: "http://127.0.0.1:1400/debug/takeover") { _ = try? await URLSession.shared.data(from: takeover) }
    let takenOver = await waitFor(4_000) { await controller.session == nil }
    check(takenOver && log.messages.contains(.takenOver(room: "Living room")), "sonos live: takeover ends the session")
    let localPaused = await player.playWhenReady == false
    check(localPaused, "sonos live: takeover pauses the local player")

    // Connecting again releases the other source first (Pause, then 300 ms) and puts our queue back
    let again = await controller.connect(groupID: living.id)
    check(again, "sonos live: connect again after a takeover")
    // A full reset queues the current song and what follows it, not the songs already played.
    let fromCurrent = edited.drop { $0.id != "local-6" }.map(\.title)
    let back = await waitForFake { $0["Living room"]?.uri == "x-rincon-queue:RINCON_LIVING01400#0" && $0["Living room"]?.queue == fromCurrent }
    check(back, "sonos live: our queue back after the takeover")

    // Opt in with PP_FAKE_SONOS_STALL set to the file the fake watches (its FAKE_SONOS_STALL): while it exists the
    // speaker hangs in TRANSITIONING, and after 12 s without progress both sides pause (spec 5.10).
    if let stallFile = ProcessInfo.processInfo.environment["PP_FAKE_SONOS_STALL"] {
        await controller.play()
        let started = await waitForFake { $0["Living room"]?.state == "PLAYING" }
        check(started, "sonos live: plays before the stall")
        FileManager.default.createFile(atPath: stallFile, contents: Data())
        let stalled = await waitFor(SonosTiming.stall + SonosTiming.trackCommandGrace + 4_000) {
            log.messages.contains(.stalled) || log.messages.contains(.serverUnreachable)
        }
        try? FileManager.default.removeItem(atPath: stallFile)
        check(stalled, "sonos live: stalled speaker noticed")
        let bothPaused = await player.playWhenReady == false
        let speakerPaused = await waitForFake { $0["Living room"]?.state == "PAUSED_PLAYBACK" }
        check(bothPaused && speakerPaused, "sonos live: stall pauses the local player and the speaker")
    }

    // Back to the Mac
    await controller.switchToLocal()
    let ended = await controller.session == nil
    check(ended, "sonos live: session ended")
    let failures = log.messages.filter { if case .failed = $0 { true } else { false } }
    check(failures.isEmpty, "sonos live: no failed commands (\(failures))")

    if let logPath, let handle = FileHandle(forReadingAtPath: logPath) {
        try? handle.seek(toOffset: UInt64(logStart))
        let lines = String(decoding: handle.readDataToEndOfFile(), as: UTF8.self).split(separator: "\n")
        try? handle.close()
        let entries = lines.compactMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
        let actions = entries.compactMap { $0["action"] as? String }
        check(!actions.contains("Next") && !actions.contains("Previous") && !actions.contains("Stop"), "sonos live: Next, Previous and Stop never sent")
        check(entries.contains { ($0["action"] as? String) == "Seek" && (($0["args"] as? [String: Any])?["Unit"] as? String) == "TRACK_NR" }, "sonos live: next went as Seek TRACK_NR")
        check(entries.contains { ($0["action"] as? String) == "RemoveTrackRangeFromQueue" && $0["fault"] == nil }, "sonos live: queue edit trimmed with RemoveTrackRangeFromQueue")
        if let takeover = entries.firstIndex(where: { ($0["event"] as? String) == "debug_takeover" }) {
            let next = entries[takeover...].compactMap { $0["action"] as? String }.prefix(3)
            check(Array(next) == ["SetPlayMode", "Pause", "RemoveAllTracksFromQueue"], "sonos live: other source paused before the reset (\(Array(next)))")
        } else { check(false, "sonos live: takeover in the log") }
        check(!entries.contains { $0["parse_error"] != nil } && !entries.contains { ($0["error"] as? Int) == 401 || ($0["fault"] as? Int) == 402 },
              "sonos live: no escaping or SOAPACTION faults")
        let headers = entries.compactMap { $0["hdr"] as? [String: Any] }
        check(!headers.isEmpty && headers.allSatisfy { header in
            header.contains { $0.key.lowercased() == "connection" && ($0.value as? String)?.lowercased() == "close" }
        }, "sonos live: Connection close on every request")
    }

    // Leave the fake as it started.
    for (offset, host) in fakeHosts.enumerated() {
        _ = try? await soap.call(host, .renderingControl, "SetVolume", [("InstanceID", "0"), ("Channel", "Master"), ("DesiredVolume", "\(20 + offset)")])
    }
}
