# Pocket Tactics

An offline chess tactics trainer for Android. Pocket Tactics downloads the open [Lichess puzzle database](https://database.lichess.org/#puzzles) onto your phone then lets you solve puzzles with no connection.

## Features

- **Fully offline play.** The whole Lichess puzzle archive (`lichess_db_puzzle.csv.zst`) is downloaded and imported into a local Room database.
- **Interactive board**
  - Tap-to-move and drag-and-drop, with legal-move highlights and a promotion picker on the promotion file.
  - Moves slide across the board, with optional move and capture sounds and haptics.
  - The opponent's setup move is played automatically, and the board is oriented to the side you play.
  - Two-stage **hints** (first the piece, then the target square), **Solution** reveal, **Retry** and **Skip**.
  - Step back and forward through the moves played, or tap any move in the history strip to jump to it.
  - Any move that delivers checkmate is accepted, even when it differs from the stored solution.
  - Once a puzzle is over, the board is free: try sidelines for either side from any move, then go back to the solution. Links open the puzzle and its source game on Lichess.
- **Filters.** Pick a rating range, or **My level** (±200 around your rating, following it as it changes), and combine any of the Lichess tactical themes (fork, pin, back-rank mate, mate in 2, …).
- **Rating and stats**
  - An Elo-style puzzle rating (starts at 1500, K = 32). A puzzle counts as a win only if you solve it with no mistakes and no hint. As on Lichess, the first mistake or hint (or revealing the solution) rates it as a loss right away, so closing the app cannot dodge it.
  - A rating-over-time chart, peak rating, current and best streak, accuracy per theme, and a list of recent puzzles; tap one to play it again (unrated).
- **Monthly refresh reminder.** Once the local catalog is more than 30 days old, the app suggests a refresh.
- **Board palettes:** Walnut Wood, Tournament Green and Slate Stone.
- Adaptive layout: a bottom navigation bar on phones and a navigation rail on wide screens.

## License

Released under the [GNU General Public License v3.0](LICENSE).

## Credits

Puzzles come from the [Lichess open database](https://database.lichess.org/), released under [CC0](https://creativecommons.org/publicdomain/zero/1.0/). Pocket Tactics isn't affiliated with Lichess.
