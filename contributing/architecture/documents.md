# Documents and policy edits

Which files agents may change, friction by origin, the document store with history and undo, export and import.

- Policy edits by asking (`policy/ConfigFiles`, `PolicyEdits`): who may change which file is a rights-table row (E4.5,
  principle 6): `almighty.file.<area>` (`policy`, `world`, `norms`, `roles`, `scripts`;
  `ConfigFiles.area`, `may`), owner by default in `rights/methods.json`, lowered only by the owner's
  `config/almighty/rights/`; a request holding one writes that area, a holder below the owner gets the agent's friction
  for grants (a granting profile only the owner chooses; walking back approvals, roles.json and kind-grants.json stays
  the owner's); the agent unasked never holds one
  (`GmGateGameTests.fileAreasAreRows`). `file` reads and writes only `policy.toml`,
  `scripts/<name>.groovy` and
  the owner's tables `rights/<name>.json`, `effects/<name>.json`, `profiles/<name>.toml` (G15: the owner origin only,
  validated by their own readers, history and undo through the store, read again within seconds, exported;
  `GmDocumentsGameTests.theOwnersRightsTablesAreDocuments`), and the mod's settings as `settings.toml` (G63, `config/almighty-common.toml`
  through a store beside it: owner origin or `almighty.file.settings`, checked against the declared settings by
  `documents/Settings`, the machine's own keys kept as they are; a write answers `changed`, each setting it moved,
  `Settings.changes`; `SettingsTest`). `PortableTest.everyStoreWriterIsExported` (G23) fails on a
  writer path that does not travel unless `ConfigFiles.STAYS` names it.
  Roles by asking: `role`
  (`policy/RoleChanges.role`, `policy/RoleCalls`; node `policy`): the console at once; a request with that player's rights
  (admin or owner, roles below their own); the agent's own initiative applies only clearing or narrowing an existing
  grant (a role no higher, ending no later; owners told), since a stored grant outlives op levels and presets;
  anything else waits for an `almighty.policy.approve` holder, bound to the player's UUID. A grant applied at once on a ticket
  (a role, or a policy write the owner's request makes that `PolicyEdits.grants` finds granting) sends the requester the
  server's own rendering of it with [Undo] of the call's change, as `grant` does (G52, `Decisions.grantReceipt`,
  `GmGrantGameTests.grantsOnATicketSendTheServersReceipt`). The name lookup runs on the bridge thread. Friction follows origin: the owner (the console, an internal caller, or a request
  whose player is an owner) applies at once; a player's request is refused (403); the agent's own initiative, on
  any preset (private too, where its floor is owner), applies at once only if `PolicyEdits.grants` finds nothing
  (preset more open or leaving private, identity verifying more people, owners added or removed, ceilings or
  floors raised, deny zones narrowed, a zone added or covering more (G31: a plugin's `almighty:zone` grants apply in its box), `agent_may` widened, ask_admin wider, confirm_first narrower, larger
  quotas); otherwise it becomes an admin confirmation that a holder of `almighty.policy.approve` decides (202; the owner
  sees a summary with the text's hash, the exact text runs when allowed, and only while `policy.toml` is still the file it
  was proposed against, else 409; owners online are told of the agent's own restricting changes). An undo is a write of the saved text
  (`undo_of`, honoured only for the newest history entry), so its approval is bound to that text; the undone version comes back by undoing that change. One
  lock (`PolicyFile.LOCK`) covers compare, history, write and reload. An agent raised to an owner ceiling only by the console editing the file. The last owner cannot be
  removed. Every write is validated (`Policy.parse`, then `PolicyFile.write`, atomic); the old file goes to
  `policy.history/` (50 kept); `/almighty policy undo` or `file {action: "undo"}` walks back. Scripts are read
  and written only by the owner. Hand edits with `/almighty reload` keep no history, and an undo after one is 409
  (the hand edit stays). Documents (E4.1, ADR-7, `documents/DocumentStore`): one store per root (`config/almighty/`,
  `<world>/almighty/`): validate → compare-and-swap (a base hash) → atomic write → the document's reloader; history by
  count (50) beside the document (`<name>.history/`, entries `<stamp>.<ext>`); undo restores the newest entry (the
  replaced text comes back by undoing that change, below) and refuses (409) while a hand edit is pending (the file differs from the store's own
  last text, `last.<ext>.sha`). Every document writer goes through it: `policy.toml` (`file`, `/almighty owner`, sign-in's
  first owner, the owner app), `norms.md` and `world.toml` of either root (`Setup.write`; its reload rereads the profile), world notes
  (`notes/<name>.md`), the owner's notes and scripts (`file`), `scripts/approved.json` (the SHA pin stays),
  `roles.json` and `kind-grants.json` (their reloads swap the live grants in). `file {action: "undo", path}` walks
  a path of `file` and the approvals back, owner only (a step back may grant); granted roles and grants to roles go back by
  `undo {change}`; `world.toml` changes go through its profile choice. A
  document's `<name>.history/` is never served as a note (`DocumentStoreTest`, `DocumentWritersTest`). Change records
  point at document history (E4.3, `documents/DocumentChanges`): every document write the store makes inside a journal
  change is listed in `changes/<id>.files.json` (`root`, `path`, `before`/`after` hashes; the texts once
  each beside the document, `<name>.history/texts/<sha>.<ext>`, `DocumentStore.keep`, where its purge reaches them; a text
  last named longer ago than `journal.max_days` goes, once a day, unless a change of the open world names it
  (`DocumentChanges.cleanUp`; the list of a change goes when the journal drops that change, `audit/JournalStore`). A world that is not open cannot be asked: one not played for longer than that may still list
  a change whose text is gone, and its undo says so) and keeps the change though it wrote no block; a write outside any change (the console, an
  owner command) opens a change of its own. `undo {change}` restores its files newest first through the store, each
  only while it still holds that change's text (else `files.conflicts`: a hand edit or a later write stays), and the
  reloaders run (`rules.json`, written by an import: the persisted rules re-created on the server thread, declared by
  the server's own `Rules`). Putting back a document others may not restore follows `file {action: undo}`'s rule
  for every document the change wrote (`DocumentChanges.restricted`, `ConfigFiles.walksBack`, #590): norms, roles, the
  owner's notes and scripts for a request holding the area's `almighty.file.<area>` row (owner by default); anything
  else (the policy, the profile, approvals, granted roles, grants to roles, the rights tables, settings, the GM's
  datapacks, a path the list does not name) only for the owner: a step back may grant and cannot wait for the owner as
  a granting write does.
  Others restore the game masters' files and `rules.json` under the usual undo rules. Rules are lever state, not documents (ADR-5, E5.2, `rules/RuleUndo`): `rules.json` saves are unrecorded
  (`DocumentStore.unrecorded`: history, no pointer); each rule a change adds or removes is a record
  of the change (`Journal.Change.rule`: the saved spec with creator and expiry, and the rule a same-named add replaced), and
  `undo {change}` applies the inverses newest first (`rules {removed, restored, conflicts}`): an added rule goes while
  it holds that spec (a never-persisted one too), a removed or replaced one comes back with its own creator and expiry
  while its name is free and it has not expired (a saved rule that did not load, an import's never-run one included,
  goes back to the unloaded list, never live; one already live again, as when an undo is retried, is skipped); putting
  back a rule of the owner's (no creator, or a creator at the owner's role) needs the owner, as for owner documents;
  the inverses record into the undo's own change. A rule's end or
  expiry is never recorded, so undoing the call that fired it never brings it back. Owners of live state save without
  their reload (`DocumentStore.save`: rules, roles). When the journal drops a change, its pointers go and the documents'
  own history stays (`GmDocumentsGameTests`). Moving to another
  server (E4.4, `documents/Portable`): `/almighty export` (console or a true owner) writes `almighty-export-<time>.zip`
  in the server folder: a manifest (format, the agents' names, the server's UUID kind `online|offline`, each file's
  hash) and the documents of `config/almighty` (policy, roles, grants, owner notes, scripts (never their approvals: imported scripts wait for this owner), profiles,
  effect tables, roles, norms, world.toml, the server's rules, the server's part of the file tree) and `<world>/almighty` (the world's own world.toml and norms, rules, its part of the file tree, mutes, the GM's datapack documents, which arrive disabled, and
  `packs.json` with its `packs/<sha1>.zip` files, copied as bytes and refused unless the SHA-1 matches the name, G6), `config/almighty-common.toml` without the
  machine's own keys and the target owner's switches (bridge address, port, TLS files, origins, public URLs, restart
  supervision, bridge, scripts and pack hosting on or off; NightConfig strips them, an import keeps the target's, G16, `PortableTest.theSettingsFileTravelsWithoutTheMachinesKeys`), never a token,
  key, sign-in state, the journal or histories; `/almighty import <file>` refuses another format and a different UUID kind (owners, roles
  and creators would point at others), writes each file through the store (the replaced text keeps history), marks
  rules of an agent without a token here `unloaded` (`Rules.load` keeps them, removable by name), reloads the policy
  and asks for a restart for rules and memory (`PortableTest`).

## The file tree

One method and tool, `file {action: read|write|append|edit|list|search|history|undo|purge, path, text?, set?, old?, base?, readers?,
writers?, subject?, query?, offset?}` is everything that outlives a conversation: memory about people,
agreements, game state, saved games and skills, notes, and the owner's tables. `documents/FileTree` routes a path;
`documents/FileAccess` holds who may read, change and purge.

- **Where.** A file is the server's (`config/almighty/files/<path>`) and outlives a world, unless its path says it is
  about this world (`FileTree.ofWorld`: `world/`, `games/`, `media/`, `rights/grants/`), then it is in
  `<world>/almighty/files/<path>`. One home per path, not two layers as for the norms: layers would need merged reading,
  listing, search, history and undo. Each root is a `DocumentStore` (atomic write, history of 50
  in `<name>.history/`, undo), the metadata in its `files.meta/<path>.json` (`readers`, `writers`, `subject`,
  `created_by`, `created`, `world`, `written_for`, and `ids`: whom each name stood for). `world` (server files only) is the world the text was last written in, its name and
  the id in `<world>/almighty/world.id` (names repeat: a new map is "world" again); in another world `read` adds
  `world` and a `note`, `list` and `search` add `world`. It changes only with the text, not with the readers. `file undo` puts
  back the world of the text it puts back, never its readers (`FileTreeTest.whatIsNotAboutAWorldOutlivesItAndSaysWhereItWasWritten`,
  `anUndoAcrossWorldsKeepsTheReadersOfNow`; `GmDocumentsGameTests.theServersFilesOutliveAWorld`). Paths are lowercased; segments `[a-z0-9_-][a-z0-9_.-]{0,63}`, at most 8 deep and 200
  characters, no `..`, no `.history`, no Windows device names (`FileTree.clean`); a file's name needs an extension
  (`FileTree.named`: the store keeps history per extension and reads a bare name as `.txt`, so `plan` and `plan.txt`
  would share one; `FileTreeTest.aFileNeedsAnExtensionSoTwinsNeverShareAHistory`). Conventional folders: `notes/`,
  `skills/<name>.md` (front matter `name` and `description` required, `FileTree.check`), `memory/<person>/` (the
  person is the default `subject`), `games/<name>/`, `world/`.
- **Owner tables are paths of the same tool.** `policy.toml`, `settings.toml`, `norms.md`, `world.toml`, `rights/`,
  `effects/`, `profiles/`, `scripts/`, `roles/`, `datapacks/` (`FileTree.table`) go to `ConfigFiles` (the
  `FileTree.Tables` seam, routed by `FileTables`), with their own rights rows, validation and friction; `read` adds the version, `write` takes
  `base` (compared again as the store writes; for `world.toml` only before), `history` reads the table's store (`ConfigFiles.stored`;
  none for `world.toml` and `datapacks/`). `world/norms.md` and `world/world.toml` are this world's own of the two
  ([knowledge](knowledge.md)). `readers`/`writers`/`subject` and `purge` are 400 on a table.
- **Grants are this world's files under `rights/`.** `rights/grants/` is no owner table (`FileTree.table` leaves it out): a
  person's consent ([policy-gate](policy-gate.md#consent-grants)) is a world file
  `rights/grants/<person>/<name>.json`. A person's write of `rights/grants/<name>.json` is filed under their own
  folder (`FileTree.grantPath`), so one join button gives every clicker their own file; the text is checked and
  stored by `Grants.normalize` (the grantor from the request, an absolute `until`), its metadata forced (readers: the
  grantor, the grantee's root, `owner`; writers: the grantor and `owner`; subject: the grantor). Writing, undoing or
  removing one (`write`, `undo`, the journal's undo through `mayRevert`) needs `FileAccess.mayWriteGrant`: the
  console, an owner, or the grantor's own act (`Who.own`: a ticket the server minted for their click,
  `Tickets.own`), never a mind on their words, not even with their ticket; given `readers`/`writers`/`subject` are 400
  (`GrantsTest.onlyThePersonsOwnClickWritesTheirGrantFiledUnderThem`).
- **Bytes.** Under `media/` a write keeps the bytes apart and the text only names them: `documents/Media`
  ([clients](clients.md#pictures-and-data-by-name-media)).
- **The manual.** `notes/<namespace>/<name>.md` are the notes the jar, mods and datapacks ship (`Knowledge.manual`:
  the base with the default agent's role first, the base alone, data notes, the role templates), read-only (403 on
  write, undo, purge); a world file never shadows one. Data notes are scanned on the server thread once per resource manager
  (`Knowledge.manual`; `/reload` makes a new one), not per list or search, and the
  rendered manual is kept until then or until the role's text changes. `answers/cut-<id>.json` is the whole of a cut answer (`mcp/Answers`,
  read only, no version, in no list or search; any other name under `answers/` is an ordinary file). `catalog/<kind>` is the live catalog (`Knowledge.catalog`),
  `list` and `search` only, paged by `offset`.
- **The logs.** `logs/` is the server's own folder, read-only (`documents/Logs`): packed logs too, `logs/almighty/` (the
  audit) for `audit` holders, the rest for `logs` holders (the owner: it has every player's words and address). Links
  out of the folder are not followed. An `offset` counts bytes, a read without one answers with the last 16,000, a search
  goes line by line, the newest file first, at most 256 MB; both run off the server thread. A search of the root does not
  read them, a rule neither.
- **Search covers what list shows.** `search` reads the owner's tables first (`FileTables.search`, on the bridge
  thread, each through the tables' own `read` as the caller, so their rows decide; a refused one, one a mind's `file:`
  drop hides, or one past `MAX_CHARS` by its listed size gives no hit; GM datapacks are not read, since reading one
  classifies the pack on the server thread), then the manual, then the game masters' files; tables get at least half of the
  `MAX_FOUND` answers, so a broad word never crowds the rest out. A search whose path is one table searches it. A
  mind's `file:` drop hides a table from `read`, the root `list` and `search` alike. The root `list` names the
  tables (`settings.toml`, the mod's settings file, among them), so "search, else list" never answers a false
  "nowhere" (game 07.12: the GM searched for a setting and concluded it was out of reach).
- **Versions.** A version is the first 32 hex characters of the text's SHA-256 (`new` for no file); `base` (6+
  characters of it, or `new`) makes a write compare-and-set: a stale one is 409 `conflict` with the version and the
  current text, or past `MAX_CONFLICT_TEXT` the word to read the file again. Empty `text` removes the file (history kept); a
  removed file with a `subject` stays in `list`, `removed: true`, for who may purge it (`DocumentStore.removed`), else
  "forget everything" would miss it. At most `max_files` files in both roots together (policy, 2000; 429 `limit`).
- **Files that grow.** `append` is a write whose text is the file's with more at its end: the same rights, checks, journal and
  event (`action: append`). When a text in the tree begins with the one it replaces, by `append` or a whole write, nothing
  keeps the earlier one again: it is the beginning of the later one. Its history entry
  (`<name>.history/starts/<stamp>.<ext>`: bytes, characters, hash) and its pointer in the change (`start`: bytes) hold its length,
  checked by hash when it is put back; additions to one file in a row are one pointer of their change. After a hand edit of
  that beginning such a version is gone, and an undo to it is 409. An undo of a change's additions is a conflict once
  others added more, as after any later write. The file itself is still replaced whole (`AtomicFiles`), so a crash never
  leaves half a line. The owner's tables keep every text whole.
- **A part of a file.** `edit` is a write whose text is worked out from the file's at that moment, under the tree's lock
  (`TextEdit`, `FileTree.Text`), so two minds that change two fields both win without a `base`; rights, checks, metadata,
  history, journal and undo are a write's (event `action: edit`). `set {path: value}` changes fields of strict JSON: dotted
  paths as in a rule's `when`, or a JSON Pointer (RFC 6901) for names with a dot, `-` after a list's last item, null takes
  a field out; numbers and the order of fields stay, one line stays one line. `old` with `text` replaces a passage that
  occurs once. An edit of an owner's table goes to the table's own writer as the
  whole text it makes, so its checks, friction and approvals are a write's. The text it was made from goes with it as a
  whole `base` (as does a write's own `base`): the store compares it as it writes, an approval given later still does, and
  an edit whose table changed in between is worked out again on the new text (`FileTables.written`). `settings.toml` merges
  what it is given, so a setting taken out of its text keeps its value; one the mod does not
  have (`Settings.unknown`: mistyped, or dropped by an update) is named (`passed_over`, the log at the start) and stops nothing. The audit gets neither `set` nor `old`, and no
  refusal quotes the file or a field in its words. Grants, `media/`, `client/`, `packs/` and roles take none. Tests: `FileTreeTest`
  from `twoWhoChangeTwoFieldsBothWin` on, `PolicyFilesTest.theOwnersTablesAreFilesOfTheTree`.
- **How long a file may be** (`FileTree.MAX_BYTES`, 1,000,000 bytes). Measured (unit-test JVM, 4 cores), one added line:
  2 ms at 64,000 bytes, 7 ms at the limit and 14 in Cyrillic, which is slower to decode; while every line kept copies of the
  whole, 15 ms at a million Latin letters, and 60 lines left 112 MB. What is left is reading, hashing and writing the file: its version is its hash, and at the limit a rule that
  adds a line every tick is past its budget (5 ms a tick) and turns off. A rewrite of a file (not an addition) still keeps
  the old text twice, in the history (50 versions) and for the journal (`journal.max_days`): a large state rewritten often costs that much disk.
  `list` and `search` read every file, so they never do it on the server thread (`FileTreeTest.theServerThreadNeverWalksTheTree`).
  An answer to a model is no reason for a cap: a text that does not fit one (`PART_CHARS`, `mcp/ResultBudget.WHOLE_FILE`)
  is read in parts by `offset` (`chars`, `next_offset`), and a part has no version, so it is never written back as the whole.
  Tests: `FileOwnershipTest` from `aFileGrowsWithoutBeingKeptAgainForEveryLine` on, `FileTreeTest.aFileGrowsToItsLimitAndThenSaysSo`,
  `ResultBudgetTest.aLongFileIsReadInParts`.
- **Access** (`FileAccess`). The caller's `Who` comes from the request (`Asker.of`: its mind, agent, the ticket's
  person and whether they are an owner); the console and in-process calls are the server. With no metadata limits
  every mind and agent reads and writes, a person only as subject. With `readers`, only its creator, its subject and
  the names listed read it (`all`, `owner`, `mind:<n>`, `agent:<n>`, or a bare name matching a mind, agent or person;
  the agent a mind runs under is not its mind). **Whom a name means** is one rule, `FileAccess.Name`, for readers, writers,
  subject and creator: as a name is written it is bound to who has it then (`FileTree.known`, `GmServer`), and the
  binding is what is compared. A player: their UUID, when it proves more than the name (`Name.proven`: `Identity.verified`,
  not version 3); a mind: `Minds.identity`, which is `<name>@<opened>`, or for a person's companion that person's UUID,
  so it is the same mind after a close and on every map. A name bound to nobody (an agent, a mind or player still to
  come, a player nobody verified, a file from before) is compared as a name until a
  write names it again: a write that leaves it alone binds nothing, so an undo gives back exactly what was there. A name the file has in any field
  keeps its binding when it is written again, since a writer repeats what it read (`Name.over`); only an ended mind's gives way to the live one of the
  name. While somebody else has the subject's name, a changed text is refused (409) to all but the subject, so what is learned of
  the later player never becomes the earlier one's (`Name.passedOn`; `read` says so in `names_note`; a rule with a fixed path gets the 409 each time). A bare name bound to a player admits no mind
  of that name. `written_for` is `Gate.as` of the call that last wrote the text (who asked, when an admin or the console allowed it), kept and walked back with it like `world`
  (`FileTreeTest`, from `aLaterMindOfTheNameIsAnother` on; `GmMindGameTests.aPrivateFileIsTheMindsNotTheNames`). `writers` must be readers; the creator keeps write. An unreadable
  file is 404 like a missing one (for `purge` too), and `list`/`search` never show its name. An earlier text keeps the
  metadata it had (`DocumentStore.folder`: `<name>.history/beside/`, and `beside` in the journal's pointer): `history`, `file
  undo` and `undo {change}` give it only to who could read it then (`FileTree.couldRead`), which is why a write, an undo, a
  revert and an import change the text before the metadata, under the tree's lock (`FileTree.whole`). `undo {change}` puts a
  file back whole, only while both its text and its metadata are as the change left them (`DocumentChanges.revertFile`). `subject` of an existing file is
  changed by whoever may purge it, or set by its creator while there is none (`FileAccess.maySetSubject`; an undo that would
  change it as well). Two places decide the rest. `FileTree.standing` says who a file belongs to and who may read it, for every
  action: its metadata; of a file whose creation was undone, that of its last kept text, so it stays what it was, as a removed
  one does; of a file put there by hand, no creator, and in `memory/<person>/` that person as subject. Only where nothing is
  there and nothing is kept is a writer the creator: a text written over kept ones of somebody else has no creator, so neither
  side may read, name a subject of or purge the other's (`FileTree.over`); an undo of that write by one who may make it brings
  the old file back, creator included. A list its writer gives has the writer in it (`FileTree.letIn`). `FileTree.land` writes a file's halves for a write, an undo, a revert and
  an import: metadata lands only with its text or on the text it names, so an import leaves out the metadata of a file removed
  on the other server (`FileOwnershipTest`). `purge` (file, history and metadata,
  from any world, since the texts lie beside the file; `undoable: none`) is for the subject, an owner or the server. `FileTree.hide` is the hook for
  per-mind hiding (a mind's drop `file:<path>`, [minds](minds.md)).
- **Journal and announcements.** Every write is declared to the store's listener, so `DocumentChanges` lists it
  in the call's change and `undo {change}` restores it (`GmDocumentsGameTests.aFileWriteIsUndoneWithItsChange`);
  `file undo` walks back one version. A journal undo by an agent or mind puts files back only when the caller
  may change each now (`DocumentChanges.treeFiles`, `FileTree.mayRevert`, checked in `Undo.revert`): an earlier,
  public metadata never comes back for someone outside the file's writers (403;
  `GmDocumentsGameTests.anUndoNeverOpensAPrivateFile`). Since a journal only names a
  document's texts by hash, a purge leaves nothing for an undo to bring back, in this world or another
  (`FileTreeTest.aPurgeOnAnyMapLeavesNoTextAnywhere`). A `file` call's
  `text` never reaches the dispatch listeners (audit, its files, receipts): they see its length (`Dispatch.UNHEARD`,
  `DispatchTest.aFilesTextNeverReachesTheListeners`). `FileTree.listen` announces each change as `file/<path>` with action, version,
  who and metadata (`GmServer` appends it to the stream; read through `FileTree.mayRead`, so a drop hides it too); the files an
  `undo {change}` puts back too, as `undo` (`FileTree.revert`), and those an import brings (`FileTree.landed`), so a rule on a file misses no change. An owner's table is announced where its store writes it
  (`GmServer.tableChanged`, `ConfigFiles.table`), whoever does: a call, a command, an import, an undo (as `write` too: the store does not say which); to every agent and mind, as
  `list` names it to them, but one whose drop hides it; an edit by hand is not heard
  (`GmDocumentsGameTests.anUndoneChangeOfAFileIsHeard`, `aChangeOfAnOwnersTableIsHeard`). Rights: `file` reads are node `knowledge`; world writes,
  undo and purge node `files.write` (guest by default: a player's ticket alone gives a person no more than the access
  rules above); table paths are node `policy` and their `file.<area>` rows.
- **Left by an update.** Files in the world's folder whose path is the server's, and `changes/files/`, are from before the
  files were the server's: nothing reads or erases them. `FileTree.unmoved` looks once at the start: a warning in the log, a
  `note` on `list` and `purge`, and 409 instead of 404 for a purge that finds nothing.
- Tests: `FileTreeTest` (CAS, hiding in list and search, owner keyword, purge by subject and owner, history and undo,
  skills, the manual, path cleaning, table classification, announcements, the cap), `PolicyFilesTest
  .theOwnersTablesAreFilesOfTheTree`, `PortableTest` (files travel); GameTests in `GmDocumentsGameTests`
  (`aFileWriteIsUndoneWithItsChange`, `aPrivateFileIsUnreadableToAnotherMindOrAgent`, `aSkillFileIsFoundBySearch`,
  `ownerTablesStayOwnerOnly`).
