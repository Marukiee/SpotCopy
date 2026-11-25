package nl.markmaaktmedia.spotcopy

/** What the sample library puts where: made up artists only (see tools/sample_covers.py). */
object Picks {
    const val user = "Sam"
    val playing = "Nova Lind" to "Orbit"
    val liked = listOf("Nova Lind", "Arlo Finch", "Riviera Youth", "Frida Holm", "Lumen Park", "The Paper Comets", "Harbour Lights", "Ada Mercer")
    val mixes = listOf(
        MixPick(1, listOf("Harbour Lights", "The Late Arrivals", "Kite Theory", "Sunken Choir")),
        MixPick(2, listOf("Frida Holm", "Signe Ek", "Ostkusten", "Elin Sjöberg")),
        MixPick(3, listOf("Lumen Park", "Low Orbit Club", "Disco Formal", "Kestrel Bay")),
        MixPick(4, listOf("Arlo Finch", "Juniper Vale", "Polly Marsh", "Hollow Pines")),
    )
    val playlists = listOf(
        PlaylistPick("Summer 2026", listOf("Riviera Youth", "The Paper Comets", "Mirela Costa", "Kestrel Bay")),
        PlaylistPick("Svenska favoriter", listOf("Frida Holm", "Signe Ek", "Ostkusten", "Elin Sjöberg")),
        PlaylistPick("Indie Night", listOf("Harbour Lights", "The Late Arrivals", "Kite Theory", "Sunken Choir")),
        PlaylistPick("Running", listOf("Lumen Park", "Low Orbit Club", "Disco Formal", "Kestrel Bay")),
    )
    val shortcuts = listOf(
        Ref.Liked, Ref.Mix(1), Ref.AlbumBy("Nova Lind"), Ref.Playlist("Summer 2026"),
        Ref.AlbumBy("Arlo Finch"), Ref.AlbumBy("Kestrel Bay"), Ref.Playlist("Svenska favoriter"), Ref.AlbumBy("Riviera Youth"),
    )
    val jumpBackIn = listOf("Lumen Park", "Harbour Lights", "Ada Mercer", "Low Orbit Club", "Frida Holm")
    val favourites = listOf("Nova Lind", "The Paper Comets", "Riviera Youth", "Harbour Lights", "Ada Mercer")
    val recentlyAdded = listOf("June Okafor", "Polly Marsh", "Disco Formal", "Mirela Costa", "Cassette Weather")
    val library = listOf(
        ShelfPick(Ref.Liked, pinned = true),
        ShelfPick(Ref.Mix(1), pinned = true),
        ShelfPick(Ref.AlbumBy("Nova Lind")),
        ShelfPick(Ref.Playlist("Summer 2026")),
        ShelfPick(Ref.Artist("The Paper Comets")),
        ShelfPick(Ref.AlbumBy("Arlo Finch")),
        ShelfPick(Ref.Playlist("Svenska favoriter")),
        ShelfPick(Ref.Artist("Riviera Youth")),
        ShelfPick(Ref.Playlist("Indie Night")),
        ShelfPick(Ref.AlbumBy("Kestrel Bay")),
        ShelfPick(Ref.Mix(2)),
        ShelfPick(Ref.Playlist("Running")),
        ShelfPick(Ref.Artist("Harbour Lights")),
        ShelfPick(Ref.AlbumBy("Lumen Park")),
        ShelfPick(Ref.AlbumBy("June Okafor")),
        ShelfPick(Ref.AlbumBy("Odile Brandt Trio")),
    )
    val genres = listOf(
        TilePick("Indie", 0xFFE1118C, listOf("Harbour Lights", "Riviera Youth", "The Paper Comets", "Kite Theory")),
        TilePick("Rock", 0xFF7D4B32, listOf("The Late Arrivals", "Ostkusten", "Sunken Choir", "Harbour Lights")),
        TilePick("Pop", 0xFF8D67AB, listOf("Ada Mercer", "Nova Lind", "Frida Holm", "Elin Sjöberg")),
        TilePick("Svensk pop", 0xFF0D72EA, listOf("Frida Holm", "Signe Ek", "Elin Sjöberg", "Ostkusten")),
        TilePick("Electronic", 0xFFD84000, listOf("Lumen Park", "Kestrel Bay", "Low Orbit Club", "Disco Formal")),
        TilePick("Soul", 0xFFBA5D07, listOf("June Okafor", "Odile Brandt Trio", "Mirela Costa", "Ada Mercer")),
        TilePick("Folk", 0xFF148A08, listOf("Juniper Vale", "Hollow Pines", "Arlo Finch", "Polly Marsh")),
        TilePick("Dance", 0xFF503750, listOf("Low Orbit Club", "Disco Formal", "Lumen Park", "Kestrel Bay")),
        TilePick("Singer-songwriter", 0xFF608108, listOf("Arlo Finch", "Polly Marsh", "Juniper Vale", "June Okafor")),
        TilePick("Jazz", 0xFF1E3264, listOf("Odile Brandt Trio", "Mirela Costa", "June Okafor", "Cassette Weather")),
    )
}
