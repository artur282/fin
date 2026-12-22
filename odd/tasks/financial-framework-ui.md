# Financial framework UI follow-ups (issue #83)

Objective: close the remaining UI gaps from #82: web FX source, goal milestones/priority UI, transfer form in Transactions; Android Plan screen management (planned events CRUD/settle/post, planning settings, reminders, investments, plan vs real) and Framework apply options.
Branch: main. Test runner: `make check`, `cd apps/fin-android && ./gradlew --no-daemon :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin`.

## Specs

- S1 Web FX source. The FX rate form includes an optional source field (default manual), sends it on create/update, and the rate list displays the source; validation and existing FX tests updated.
- S2 Web goal milestones and priority. Goals page includes priority in the create form and displays priority/required/buffer; each goal lists its milestones (loaded from the API) with reached state, supports adding a milestone (name, target, optional date, minor-unit aware) and deleting one.
- S3 Web transfers. Transactions page exposes a transfer form (from/to accounts, date, amount, optional target amount, description) posting /v1/transfers, refreshing accounts/transactions and showing success/error; invalid inputs validated.
- S4 Android Plan management. Plan screen supports creating and deleting planned events (name, date, direction, amount minor units with preview, currency, scenario, recurrence, include in projection, optional account), settle/post actions on events, editing planning settings (needs/wants/savings/expected monthly income), reminders (add, complete, delete) and investments (add, delete with totals), plus plan-vs-real table; view model/API/tests cover these.
- S5 Android Framework apply options. Framework preview allows choosing which sections to apply (accounts, categories, goal, planned events, investments, reminders, conversion) before applying; API request carries the toggles.
- S6 Verification and release. Web tests/typecheck, Android unit tests/build, full make check green; commits with (#83); issue closed; release 0.2.6 if worthy; docs updated.

## Tasks

- T1 [S1-S3] inline - done - web UI follow-ups + tests
- T2 [S4-S5] inline - done - Android Plan management + Framework apply options + tests
- T3 [S6] inline - done - verification, docs, commits, close issue, release decision

## Log

- L1 (user, verbatim): "continua hasta que tengas todo listo"
- L2: After #82/v0.2.5 release, listed UI limitations remain; GitHub issue #83 created for them.

- L3: Done. Web: FX source/display, Goals milestones + priority, Transaction transfer form, tests 303 green + typecheck. Android: Plan management UI (settings, plan vs real, events settle/post/delete, reminders, investments) and Framework apply toggles; gradle testDebugUnitTest + assembleDebug + compileDebugAndroidTestKotlin green. Verified web/Android suites; docs updated.
