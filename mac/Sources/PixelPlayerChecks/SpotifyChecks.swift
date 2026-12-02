import Foundation
import PixelPlayerKit

/// Checks of the Spotify part of the kit, with no network: PKCE, the login page, the answers it reads.
func spotifyChecks() {
    // The example from RFC 7636, appendix B.
    check(SpotifyPKCE.challenge(for: "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk") == "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", "spotify: PKCE challenge as RFC 7636")
    let verifier = SpotifyPKCE.randomText(64)
    check(verifier.count == 64 && verifier.allSatisfy { $0.isLetter || $0.isNumber || "-._~".contains($0) }, "spotify: verifier of 64 allowed characters")

    let base = URL(string: "https://accounts.spotify.com")!
    let login = SpotifyWeb.authorizeURL(accountsBase: base, clientID: "abc123", challenge: "CH", state: "ST")
    let items = URLComponents(url: login, resolvingAgainstBaseURL: false)?.queryItems ?? []
    func value(_ name: String) -> String? { items.first { $0.name == name }?.value }
    check(login.absoluteString.hasPrefix("https://accounts.spotify.com/authorize?"), "spotify: login page address")
    check(value("client_id") == "abc123" && value("response_type") == "code" && value("code_challenge_method") == "S256"
          && value("code_challenge") == "CH" && value("state") == "ST", "spotify: login page fields")
    check(value("redirect_uri") == "pixelplaymod://spotify-callback", "spotify: the phone's redirect address, so the dashboard needs no change")
    check(value("scope") == "user-library-read", "spotify: only reading the liked songs is asked")

    check(SpotifyWeb.code(from: URL(string: "pixelplaymod://spotify-callback?code=XYZ&state=ST")!, state: "ST") == "XYZ", "spotify: code from the answer")
    check(SpotifyWeb.code(from: URL(string: "pixelplaymod://spotify-callback?code=XYZ&state=OTHER")!, state: "ST") == nil, "spotify: an answer to another login is refused")
    check(SpotifyWeb.code(from: URL(string: "pixelplaymod://spotify-callback?error=access_denied&state=ST")!, state: "ST") == nil, "spotify: a refused login has no code")

    let token = SpotifyWeb.tokenRequest(accountsBase: base, form: SpotifyWeb.codeForm(code: "c/d", clientID: "id", verifier: "v~1"))
    let body = String(data: token.httpBody ?? Data(), encoding: .utf8) ?? ""
    check(token.url?.absoluteString == "https://accounts.spotify.com/api/token" && token.httpMethod == "POST", "spotify: token request address")
    check(body == "grant_type=authorization_code&code=c%2Fd&redirect_uri=pixelplaymod%3A%2F%2Fspotify-callback&client_id=id&code_verifier=v~1", "spotify: token form, escaped")

    let now = Date(timeIntervalSince1970: 1_000_000)
    let first = try? SpotifyWeb.tokens(from: Data(#"{"access_token":"A1","token_type":"Bearer","expires_in":3600,"refresh_token":"R1"}"#.utf8), now: now)
    check(first == SpotifyTokens(accessToken: "A1", refreshToken: "R1", expiresAt: now.addingTimeInterval(3600)), "spotify: tokens read")
    let refreshed = try? SpotifyWeb.tokens(from: Data(#"{"access_token":"A2","expires_in":3600}"#.utf8), now: now, keeping: "R1")
    check(refreshed?.refreshToken == "R1" && refreshed?.accessToken == "A2", "spotify: the old refresh token stays when none comes")
    check((try? SpotifyWeb.tokens(from: Data(#"{"error":"invalid_grant"}"#.utf8))) == nil, "spotify: an error answer has no tokens")
    check(first?.isFresh(at: now.addingTimeInterval(3000)) == true && first?.isFresh(at: now.addingTimeInterval(3550)) == false, "spotify: refreshed a minute early")
    let kept = first.flatMap { try? JSONEncoder().encode($0) }.flatMap { try? JSONDecoder().decode(SpotifyTokens.self, from: $0) }
    check(kept != nil && kept == first, "spotify: the login comes back the same from the settings")

    let search = SpotifyWeb.searchURL(apiBase: URL(string: "https://api.spotify.com")!, query: "Tom & Jerry")
    check(search.absoluteString == "https://api.spotify.com/v1/search?q=Tom%20%26%20Jerry&type=track&limit=10", "spotify: search address, ten songs")

    let answer = #"""
    {"tracks":{"items":[
      {"id":"4uLU6hMCjMI75M1A2tKUQC","name":"Song One","duration_ms":201000,"is_playable":true,
       "artists":[{"name":"First"},{"name":"Second"}],
       "album":{"id":"alb1","name":"The Album","release_date":"2021-03-04",
                "images":[{"url":"https://i.scdn.co/image/big","width":640},{"url":"https://i.scdn.co/image/mid","width":300},{"url":"https://i.scdn.co/image/small","width":64}]}},
      {"id":"6rqhFgbbKwnb9MLmUQDhG6","name":"Not Here","duration_ms":1000,"is_playable":false,"artists":[],"album":{}},
      {"id":"bad id","name":"Broken","artists":[],"album":{}}
    ]}}
    """#
    let tracks = SpotifyWeb.tracks(from: Data(answer.utf8))
    check(tracks.count == 1, "spotify: unplayable and broken songs left out")
    if let track = tracks.first {
        check(track.title == "Song One" && track.artists == ["First", "Second"] && track.album == "The Album" && track.albumID == "alb1", "spotify: song fields")
        check(track.durationMs == 201_000 && track.year == 2021 && track.uri == "spotify:track:4uLU6hMCjMI75M1A2tKUQC", "spotify: length, year and URI")
        check(track.coverURL?.absoluteString == "https://i.scdn.co/image/mid", "spotify: the picture closest to 300")
    }
    check(SpotifyWeb.displayName(from: Data(#"{"display_name":"Mark"}"#.utf8)) == "Mark", "spotify: account name")

    check(SpotifyWeb.savedTracksURL(apiBase: URL(string: "https://api.spotify.com")!, offset: 100).absoluteString
          == "https://api.spotify.com/v1/me/tracks?limit=50&offset=100", "spotify: liked songs address, 50 a page")
    let likes = #"""
    {"items":[
      {"added_at":"2026-11-30T20:15:00Z","track":{"id":"4uLU6hMCjMI75M1A2tKUQC","name":"Liked One","duration_ms":180000,
       "artists":[{"name":"Someone"}],"album":{"id":"alb2","name":"Liked Album","release_date":"2020","images":[]}}},
      {"added_at":"2026-11-29T10:00:00Z","track":null},
      {"added_at":"2026-11-28T10:00:00Z","track":{"id":"local file","name":"Local","artists":[],"album":{}}}
    ],"next":"https://api.spotify.com/v1/me/tracks?offset=50&limit=50"}
    """#
    let page = SpotifyWeb.savedTracks(from: Data(likes.utf8))
    check(page.tracks.count == 1 && page.more, "spotify: liked songs read, gone and local songs left out, another page follows")
    check(page.tracks.first?.track.title == "Liked One" && page.tracks.first?.likedAt == ISO8601DateFormatter().date(from: "2026-11-30T20:15:00Z"),
          "spotify: liked song with the moment it was liked")
    check(SpotifyWeb.savedTracks(from: Data(#"{"items":[],"next":null}"#.utf8)).more == false, "spotify: the last page of liked songs")
    check(SpotifyWeb.reason(from: Data(#"{"error":{"status":403,"message":"Forbidden"}}"#.utf8), status: 403) == "Forbidden", "spotify: Spotify's own reason")

    // The Spotify app as the engine on this Mac: the lines it is driven with, and what it says back.
    let play = SpotifyAppScript.play("spotify:track:4uLU6hMCjMI75M1A2tKUQC", at: 61.5)
    check(play?.contains(#"play track "spotify:track:4uLU6hMCjMI75M1A2tKUQC""#) == true && play?.contains("set player position to 61.50") == true,
          "spotify app: play a track from a moment")
    check(SpotifyAppScript.play("spotify:track:4uLU6hMCjMI75M1A2tKUQC", at: 0)?.contains("player position") == false, "spotify app: from the start, no seek")
    check(SpotifyAppScript.play(#"spotify:track:abc" & do shell script "x"#, at: 0) == nil && SpotifyAppScript.play("spotify:album:4uLU6hMCjMI75M1A2tKUQC", at: 0) == nil,
          "spotify app: only a plain track address goes into a script")
    check(SpotifyAppScript.seek(12.25) == #"tell application id "com.spotify.client" to set player position to 12.25"#, "spotify app: seek with a decimal point")
    check(SpotifyAppScript.volume(140).hasSuffix("to 100") && SpotifyAppScript.volume(-3).hasSuffix("to 0"), "spotify app: volume kept within 0 to 100")
    check(SpotifyAppScript.parse("playing|61,25|214000|spotify:track:4uLU6hMCjMI75M1A2tKUQC")
          == SpotifyAppScript.State(playing: true, positionSeconds: 61.25, durationSeconds: 214, trackURI: "spotify:track:4uLU6hMCjMI75M1A2tKUQC"),
          "spotify app: state read, with a decimal comma")
    check(SpotifyAppScript.parse("paused|3.5|180000|spotify:track:x")?.remaining == 176.5, "spotify app: time left of the song")
    check(SpotifyAppScript.parse("garbage") == nil, "spotify app: an answer that is not a state")
}
