---
title: "Module 3b: The live load view"
sidebar_label: "3b. Live load view"
sidebar_position: 5
---

# Module 3b: The live load view

**Track:** Load · **Status:** to come · **Lab:** [`live-load-view`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/live-load-view)

TODO(wave2): this module covers Δ195 (live load view in the SPA), which is being merged now. Its lesson, lab and self-check are written when it lands; until then the lab folder holds only its README.

## Objectives

After this module you will be able to:

- watch throughput, latency percentiles and errors while a load run is still going;
- spot a breaching SLO before the run ends and stop it;
- compare a live run with an earlier one.

## Lab

The lab will run the module 3 load case for longer, watch it in the web console and stop a run whose p99 drifts above its threshold.

## Until then

- [Load metrics export](../how-to/load-metrics-export.md) streams the same numbers to Prometheus, InfluxDB or OTLP today.
- [Module 3: Load and SLOs](load-and-slos.md) covers the gate itself.
