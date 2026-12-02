# Simon Ledger API Guidelines (`AGENTS.md`)

Stack: Spring Boot 3.5 / Java 21 / Maven. Default branch: `master`. `.worktrees/` is already ignored in `.gitignore`.

## 1. Branch & Worktree Workflow (Required by Default)

Do not develop features, fixes, or refactors directly on `master` in the primary checkout. Isolate each task in its own branch and worktree (tiny single-file doc/typo tweaks with no concurrent work may be exempted only if explicitly agreed by the user):

```powershell
git fetch origin # when remote is reachable
git worktree add -b <type>/<short-slug> .worktrees/<short-slug> master
```

- **Branch prefixes**: `feat/`, `fix/`, `perf/`, `refactor/`, `docs/`.
- **Cross-repo coordination**: if the change alters API contracts consumed by `simon_ledger_flutter` or `simon-ledger-admin`, use the same `<type>/<short-slug>` branch and `.worktrees/<short-slug>` directory name across affected repos, and **merge `simon-ledger-api` back to `master` first**.

## 2. Worktree Environment

Maven shares the local `~/.m2` repository cache across worktrees automatically. Copy any untracked local override config (if used) into the worktree before starting the server locally.

## 3. Testing & Pre-Merge Gate

1. Add or update JUnit / Spring tests covering new endpoints, service rules, and edge cases.
2. Sync latest `master` into your worktree branch and resolve any conflicts:
   ```powershell
   git merge master
   ```
3. Run the test suite after syncing `master`:
   ```powershell
   mvn test
   ```

## 4. Merge Back & Cleanup (Mandatory)

From the primary checkout on `master`:

```powershell
git checkout master
git merge --no-ff <type>/<short-slug> # or fast-forward after syncing master
git worktree remove .worktrees/<short-slug>
git worktree prune
git branch -d <type>/<short-slug>
```

Do not leave dangling worktrees, temporary logs, or stale local branches behind.
