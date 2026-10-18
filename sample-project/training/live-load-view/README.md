# Lab: Load and SLOs: watching a load run live in the console

The lesson and the steps are on the module page, [`docs/training/live-load-view.md`](../../../docs/training/live-load-view.md).

- `start/`: where you work; the `TODO` comments say what to add.
- `solution/`: one way to finish it.
- `lab.json`: what "done" means.

Start the training shop (`java tools/training/TrainingLabs.java serve` from the repository folder), work in `start/`
with the web console (`gatf ui 9080 .`), then check your work (it starts `gatf ui` itself, on a free port):

```bash
java tools/training/TrainingLabs.java verify live-load-view --jar <path to gatf.jar>
```
