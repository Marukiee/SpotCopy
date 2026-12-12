import Foundation
@testable import PixelPlayerKit

/// A second address for the server, such as Tailscale (Mark, 2026-12-12): how a typed address is read, which requests
/// move, and which may go again to the other address. With PP_ROUTE_AWAY=<fake Navidrome> set, also live: the login
/// address is a port nobody listens on, so every call must find the second address.
func routeChecks() async {
    let login = "http://192.168.1.10:4533"
    check(ServerRoute.awayAddress("100.101.102.103", login: login) == "http://100.101.102.103:4533", "a bare address takes the login's port")
    check(ServerRoute.awayAddress(" 100.101.102.103:8080 ", login: login) == "http://100.101.102.103:8080", "a typed port stays")
    check(ServerRoute.awayAddress("https://music.tail1234.ts.net", login: login) == "https://music.tail1234.ts.net", "a typed scheme stays as typed")
    check(ServerRoute.awayAddress("100.101.102.103", login: "https://music.example.com") == "http://100.101.102.103", "a login without a port adds none")
    check(ServerRoute.awayAddress("100.101.102.103/navidrome/", login: login) == "http://100.101.102.103:4533/navidrome", "a path stays after the port")
    check(ServerRoute.awayAddress("   ", login: login) == "", "an empty field is no second address")
    check(ServerRoute.awayAddress("://", login: login) == nil && ServerRoute.awayAddress(":4533", login: login) == nil, "not an address")

    let route = ServerRoute(login: URL(string: login + "/")!, away: "http://100.101.102.103:4533")
    let client = SubsonicClient(config: SubsonicConfig(server: URL(string: login + "/")!, user: "listener", password: "secret"), route: route)
    let stream = client.streamURL(id: "so-1")
    check(stream.absoluteString.hasPrefix(login + "/rest/stream?"), "a stream address is built on the login, for the speakers")
    check(client.reach(stream) == stream, "at home the login address is used")
    route.use(away: true)
    check(route.viaAway, "requests go to the second address")
    check(client.reach(stream).absoluteString.hasPrefix("http://100.101.102.103:4533/rest/stream?"), "away only the base moves")
    check(client.reach(stream).query == stream.query, "the rest of the address stays")
    check(client.streamURL(id: "so-1").absoluteString.hasPrefix(login + "/"), "built addresses stay on the login while away")
    let elsewhere = URL(string: "https://i.scdn.co/image/ab67616d")!
    check(client.reach(elsewhere) == elsewhere, "another server's address stays")
    check(route.alternative(to: stream, after: stream)?.host == "100.101.102.103", "after the login, the second address")
    check(route.alternative(to: stream, after: client.reach(stream)) == stream, "after the second address, the login")
    check(route.alternative(to: elsewhere, after: elsewhere) == nil, "another server has no other address")
    route.away = nil
    check(!route.viaAway && client.reach(stream) == stream, "clearing the second address goes home")
    route.use(away: true)
    check(!route.viaAway, "no second address, nowhere else to go")
    // A start away from home: the second address at once when that is where requests went last time, never without one.
    check(ServerRoute(login: URL(string: login)!, away: "http://100.101.102.103:4533", viaAway: true).viaAway, "a kept route goes away at once")
    check(!ServerRoute(login: URL(string: login)!, away: nil, viaAway: true).viaAway, "no kept route without a second address")
    let plain = SubsonicClient(config: SubsonicConfig(server: URL(string: login)!, user: "listener", password: "secret"))
    check(plain.reach(stream) == stream, "a client without a route never moves")

    check(ServerRoute.unsent(URLError(.cannotConnectToHost)) && ServerRoute.unsent(URLError(.cannotFindHost)), "no connection: surely not sent")
    check(!ServerRoute.unsent(URLError(.timedOut)) && !ServerRoute.unsent(URLError(.networkConnectionLost)), "a time-out may have been sent")
    check(!ServerRoute.unsent(SubsonicError.server(code: 70, message: "Not found")), "a server's no is an answer")
    check(ServerRoute.noAnswer(URLError(.timedOut)) && !ServerRoute.noAnswer(URLError(.cancelled)), "a time-out is no answer, a cancel isn't tried again")

    // Live, against the fake Navidrome from the Android repo, with nobody on the login address.
    guard let away = ProcessInfo.processInfo.environment["PP_ROUTE_AWAY"] else { return }
    let dead = URL(string: "http://127.0.0.1:9")!
    let user = ProcessInfo.processInfo.environment["PP_STUB_USER"] ?? "sample"
    let password = ProcessInfo.processInfo.environment["PP_STUB_PASSWORD"] ?? "sample"
    func live() -> (ServerRoute, SubsonicClient) {
        let route = ServerRoute(login: dead, away: away)
        return (route, SubsonicClient(config: SubsonicConfig(server: dead, user: user, password: password), route: route))
    }
    do {
        let (route, client) = live()
        try await client.ping()
        check(route.viaAway, "live: a call without answer at home finds the second address and stays there")
        let cover = try await client.albums(size: 1).first?.coverArt ?? ""
        let (data, _) = try await client.data(from: client.coverArtURL(id: cover, size: 300))
        check(data.count > 1000, "live: a cover comes from the second address")
    } catch { check(false, "live: ping over the second address (\(error))") }
    do {
        let (route, client) = live()
        let made = try await client.createPlaylist(name: "Route check", songIDs: [])
        check(made != nil && route.viaAway, "live: a change that surely never arrived goes to the second address")
        if let id = made?.id { try await client.deletePlaylist(id: id) }
    } catch { check(false, "live: a change over the second address (\(error))") }
    do {
        let (route, client) = live()
        let started = Date()
        await client.pickRoute()
        check(route.viaAway && Date().timeIntervalSince(started) < 5, "live: picking takes the second address when home is gone")
        let back = ServerRoute(login: URL(string: away)!, away: "http://127.0.0.1:9", viaAway: true)
        await SubsonicClient(config: SubsonicConfig(server: URL(string: away)!, user: user, password: password), route: back).pickRoute()
        check(!back.viaAway, "live: home again when the login answers")
    }
}
