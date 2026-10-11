---
title: "Module 4c: Database testing"
sidebar_label: "4c. Database testing"
sidebar_position: 8
---

# Module 4c: Database testing

**Track:** Workflow and data · **Status:** to come · **Lab:** [`database-testing`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/database-testing)

TODO(wave2): this module covers Δ185 (database assertions), Δ199 and Δ200 (more stores) and Δ201 (fixtures and state diff), which is being merged now. Its lesson, lab and self-check are written when it lands; until then the lab folder holds only its README.

## Objectives

After this module you will be able to:

- assert on database state after an API call or a UI step;
- load fixtures before a test and compare the state after it with a diff;
- test a database on its own, with read-only assertion connections and bound values.

## Lab

The lab will place an order through the API and assert the order row, then reset the data with a fixture.

## Until then

- [Database data sources](../how-to/database-data-sources.md) covers SQL and MongoDB data sources and hooks today.
