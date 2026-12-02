"""Tests voor de regels rond de akkoordenmap (zonder modellen). Gebruik: python3 test_regels.py"""
import os
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
os.environ["AKKOORDEN_DATA"] = tempfile.mkdtemp()
import herken as h  # noqa: E402

BLAD = "{title: %s}\n{artist: %s}\n\n[G]la la [D]la\n"


def leeg_rapport():
    return {k: [] for k in ("vervangen", "overgedragen", "met_de_hand_weg")}


def main():
    m = Path(tempfile.mkdtemp())
    (m / "Band, Echt Nummer.cho").write_text(BLAD % ("Echt Nummer", "Band"))
    # koppelen zoals de apps: hoofdletters, accenten, (Live), feat., een letter verschil
    b = h.lees_bladen(m)
    assert h.heeft_blad(b, "Band", "Echt Nummer")
    assert h.heeft_blad(b, "band", "Écht nummer (Live)")
    assert h.heeft_blad(b, "Band feat. Iemand", "Echt Numer")
    assert not h.heeft_blad(b, "Band", "Ander Nummer")
    # zoals de apps (2 x gedeelde woorden / samen) en ruimer: versiewoorden, medleys, andere schrijfwijze artiest
    (m / "Duo, Someone To You Acoustic.cho").write_text(BLAD % ("Someone To You Acoustic", "Duo"))
    (m / "Hall en Oates, Rich Girl.cho").write_text(BLAD % ("Rich Girl", "Hall & Oates"))
    (m / "Strokes, Someday.cho").write_text(BLAD % ("Someday", "The Strokes"))
    b = h.lees_bladen(m)
    assert h.heeft_blad(b, "Duo", "Someone to You")
    assert h.heeft_blad(b, "Daryl Hall & John Oates", "Rich Girl")
    assert h.heeft_blad(b, "Band", "Echt Nummer - Remastered 1996")
    assert h.heeft_blad(b, "Band", "Iets Anders / Echt Nummer")
    assert h.heeft_blad(b, "Band", "Echt Nummer;Echt Nummer")
    assert not h.heeft_blad(b, "Two Door Cinema Club", "Someday")
    assert h.woorden_gelijk("someone to you", "someone to you acoustic") >= 0.85
    assert not h.heeft_blad(b, "Iemand Anders", "Echt Nummer")  # "Andere Band" past wel: de een bevat de ander, net als in de apps

    # nooit overschrijven
    naam = h.bestandsnaam("Band", "Nieuw: Nummer?")
    assert naam == "Band, Nieuw Nummer (automatisch).cho", naam
    tekst = h.MARKER + "\n" + BLAD % ("Nieuw: Nummer?", "Band")
    assert h.schrijf_nieuw(m, naam, tekst)
    assert not h.schrijf_nieuw(m, naam, "iets anders")
    assert (m / naam).read_text() == tekst
    assert not [p for p in m.iterdir() if p.name.endswith(".tmp")]

    staat = {"geschreven": {}, "met_de_hand": {}, "met_de_hand_weg": {}, "overgeslagen": {}}
    staat["geschreven"][naam] = {"sha": h.sha(tekst), "sleutel": "band|nieuw nummer", "artist": "Band",
                                 "title": "Nieuw: Nummer?"}
    # nog geen echt blad: blijft staan
    r = leeg_rapport()
    h.opruimen(m, staat, h.lees_bladen(m), r)
    assert (m / naam).exists() and naam in staat["geschreven"] and not any(r.values())

    # echt blad komt erbij: eigen blad gaat weg, met een versie
    (m / "Band, Nieuw Nummer.cho").write_text(BLAD % ("Nieuw Nummer", "Band"))
    r = leeg_rapport()
    h.opruimen(m, staat, h.lees_bladen(m), r)
    assert not (m / naam).exists() and r["vervangen"] and naam not in staat["geschreven"]
    assert list((m / ".versies" / naam[:-4]).iterdir())

    # met de hand veranderd: blijft staan
    naam2 = h.bestandsnaam("Band", "Tweede")
    t2 = h.MARKER + "\n" + BLAD % ("Tweede", "Band")
    h.schrijf_nieuw(m, naam2, t2)
    staat["geschreven"][naam2] = {"sha": h.sha(t2), "sleutel": "band|tweede", "artist": "Band", "title": "Tweede"}
    (m / naam2).write_text(BLAD % ("Tweede", "Band") + "[C]eigen regel\n")
    (m / "Band, Tweede.cho").write_text(BLAD % ("Tweede", "Band"))
    r = leeg_rapport()
    h.opruimen(m, staat, h.lees_bladen(m), r)
    assert (m / naam2).exists() and r["overgedragen"] == [naam2] and naam2 in staat["met_de_hand"]

    # met de hand weggehaald: onthouden, komt niet terug
    naam3 = h.bestandsnaam("Band", "Derde")
    t3 = h.MARKER + "\n" + BLAD % ("Derde", "Band")
    h.schrijf_nieuw(m, naam3, t3)
    staat["geschreven"][naam3] = {"sha": h.sha(t3), "sleutel": "band|derde", "artist": "Band", "title": "Derde"}
    (m / naam3).unlink()
    r = leeg_rapport()
    h.opruimen(m, staat, h.lees_bladen(m), r)
    assert "band|derde" in staat["met_de_hand_weg"] and r["met_de_hand_weg"] == [naam3]

    # goedgekeurd in de app (markering weg, zelfde bestand): geen probleem bij nakijken, daarna van de gebruiker
    naam4 = h.bestandsnaam("Band", "Vierde Nummer")
    t4 = h.MARKER + "\n# zekerheid 90% (twee herkenners eens)\n" + BLAD % ("Vierde Nummer", "Band")
    h.schrijf_nieuw(m, naam4, t4)
    staat["geschreven"][naam4] = {"sha": h.sha(t4), "sleutel": "band|vierde nummer", "artist": "Band", "title": "Vierde Nummer"}
    (m / naam4).write_text(BLAD % ("Vierde Nummer", "Band"))
    assert not [p for n, p in h.nakijken_alles(m, staat) if p]
    r = leeg_rapport()
    h.opruimen(m, staat, h.lees_bladen(m), r)
    assert r["overgedragen"] == [naam4] and naam4 in staat["met_de_hand"] and (m / naam4).exists()
    assert h.heeft_blad(h.lees_bladen(m), "Band", "Vierde Nummer")

    # Syncthing-conflicten en punt-bestanden tellen niet mee
    (m / "Band, Vierde.sync-conflict-20261202.cho").write_text(BLAD % ("Vierde", "Band"))
    (m / ".Band, Vijfde.cho").write_text(BLAD % ("Vijfde", "Band"))
    b = h.lees_bladen(m)
    assert not h.heeft_blad(b, "Band", "Vierde") and not h.heeft_blad(b, "Band", "Vijfde")
    # Generate chords in de app vraagt een nummer op artiest en titel: precies gelijk gaat voor, anders zoals de apps
    nummers = [{"artist": "Band", "title": "Echt Nummer Extra"}, {"artist": "Band", "title": "Echt Nummer"},
               {"artist": "Andere Band", "title": "Echt Nummer"}, {"artist": "Duo", "title": "Héél Mooi"}]
    assert h.kies_nummer(nummers, "Band", "Echt Nummer") is nummers[1]
    assert h.kies_nummer(nummers, "andere band", "echt nummer") is nummers[2]
    assert h.kies_nummer(nummers, "Duo", "Heel mooi (Live)") is nummers[3]
    assert h.kies_nummer(nummers, "Duo feat. Iemand", "Heel Mooi") is nummers[3]
    assert h.kies_nummer(nummers, "Band", "Iets Anders") is None
    assert h.kies_nummer(nummers, "Niemand", "Echt Nummer") is None
    print("alle regels kloppen")


if __name__ == "__main__":
    main()
