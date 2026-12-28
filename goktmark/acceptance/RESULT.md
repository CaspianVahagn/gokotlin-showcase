# Result

Original: https://github.com/yuin/goldmark at commit 988c1c991c2ba6a745fba04403eec5ad45559d31 (v2.2.0, MIT), built with a command line front end with the same flags (`tools/goldmark-ref`).

| group | runs |
|---|---:|
| upstream: CommonMark spec (652 examples, two flag sets) | 1304 |
| upstream: goldmark test files | 636 |
| documents (15) | 61 |
| hostile (28) | 86 |
| random (300) | 900 |
| command line | 17 |
| total | 3004 |

| program | result |
|---|---|
| original | 3004/3004 passed |
| port | 3004/3004 passed |

Documented differences: none.
