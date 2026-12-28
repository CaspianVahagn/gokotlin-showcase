# Result

Original: <https://github.com/raeperd/realworld.go> (MIT licence) at commit 57a13802b1bdbc97190fe753745490fa3fa0cbc8. The expected results were recorded from that commit with one change: the handlers that get, list and delete articles and comments run their statements in one transaction. The unchanged commit passes all 27 cases with `STRICT=1` as well. All inputs are written for this data set; no file of the original is included.

| Group | Cases | HTTP responses |
|---|--:|--:|
| story | 2 | 138 |
| accounts | 3 | 104 |
| hostile | 13 | 700 |
| protocol | 3 | 199 |
| clients | 3 | 412 |
| cli | 3 | 9 (and 17 program starts) |
| all | 27 | 1562 |

| Program | Result |
|---|---|
| original | 27/27 passed (`STRICT=1`) |
| port | 26/27 passed, 1 documented difference |

All other responses, logs, exit codes and database contents of the port are equal. The documented difference is described in `README.md`.
