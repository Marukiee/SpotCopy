# akkoorden-herkennen

[English](README.md)

Maakt conceptbladen met akkoorden (ChordPro) voor nummers in een lokale muziekmap die nog geen blad hebben. SpotCopy
voor Android en Mac en PixelPlayer lezen ze uit de gedeelde akkoordenmap zoals elk ander blad.

Zo werkt het, per nummer:

1. Demucs (htdemucs) haalt de zang los van de band.
2. madmom vindt de tellen, de maten en de toonsoort.
3. BTC (ISMIR 2019) herkent majeur- en mineurakkoorden op de band, een akkoord per tel, wissels bij voorkeur op tel 1
   en 3.
4. mlx-whisper tijdt de gezongen woorden; de getimede songtekst komt van LRCLIB; elke wissel komt op het dichtstbijzijnde
   woord.
5. Een tweede herkenner (Chord-CNN-LSTM) luistert mee. Zijn de twee het over minder dan 70% van het nummer eens, dan komt
   er geen blad.

Gemeten tegen 32 bestaande bladen waarop niet is afgesteld: ongeveer 64% van de tijd het goede akkoord, 64% van de
wissels op precies het goede woord, 85% op het goede woord of een ernaast. Een concept om na te kijken, geen af blad.

## Regels

- Alleen nummers zonder blad (gekoppeld op titel en artiest, zoals de apps).
- Overschrijft nooit een bestand. Nieuwe bestanden heten `Artiest, Titel (automatisch).cho`.
- Eerste regel is altijd `# automatisch gemaakt`; de apps slaan regels met `#` over.
- Komt er een echt blad voor hetzelfde nummer, dan gaat het eigen blad naar `.versies/` en weg, maar alleen als het nog
  precies is zoals de tool het schreef. Een blad dat met de hand is veranderd of weggehaald, blijft met rust en komt
  nooit opnieuw.
- Een bestand `PAUZE` in de datamap houdt elke ronde tegen.

## Installeren

Alles staat in `~/Library/Application Support/akkoorden-herkennen` (scripts, Python-omgeving, modellen, staat,
rapporten), nooit in deze repo. Modelgewichten zitten hier niet bij.

```bash
./installeer.sh --pip --btc PAD_NAAR_BTC --cnnlstm PAD_NAAR_CHORD_CNN_LSTM --muziek ~/Music --akkoorden PAD_NAAR_AKKOORDENMAP
```

`--van-venv PAD` kopieert een bestaande omgeving in plaats van te downloaden. Whisper large-v3-turbo (MLX) en htdemucs
moeten al in de Hugging Face-cache staan. Na een wijziging aan de scripts: `./installeer.sh --alleen-app`.

## Draaien

```bash
~/Library/Application\ Support/akkoorden-herkennen/venv/bin/python ~/Library/Application\ Support/akkoorden-herkennen/app/herken.py --max-minuten 120
```

`--proef MAP` schrijft naar MAP, `--limiet N` stopt na N nummers, `--nakijken` kijkt alleen de eigen bladen na. Elke
ronde schrijft een JSON-rapport in `rapporten/`. Ongeveer 25 tot 60 seconden per nummer op een M2 Max.

`--artiest A --titel T` maakt op verzoek een blad voor dat ene nummer (Generate chords in SpotCopy voor de Mac). De
lijsten van overgeslagen nummers tellen dan niet, en regels `@@ {json}` melden elke stap en de uitkomst: `geschreven`
(met het bestand), `onzeker`, `heeft_blad`, `geen_bestand`, `lengte`, `geheugen`, `pauze` of `fout`. Vanuit een app
vindt hij ffmpeg in Homebrew vanzelf.

Licenties: BTC en Chord-CNN-LSTM zijn MIT; de madmom-modellen alleen voor niet-commercieel gebruik.
