# Lab: CI integration: run notifications

The lesson and the steps are on the module page, [`docs/training/notifications.md`](../../../docs/training/notifications.md).

- `start/`: where you work; the Lab section of the module page says what to add.
- `solution/`: one way to finish it.
- `lab.json`: what "done" means.

Start the training shop (`java tools/training/TrainingLabs.java serve` from the repository folder), work in `start/`
with the web console (`gatf ui 9080 .`), then check your work (it starts `gatf ui` itself, on a free port):

```bash
java tools/training/TrainingLabs.java verify notifications --jar <path to gatf.jar>
```
