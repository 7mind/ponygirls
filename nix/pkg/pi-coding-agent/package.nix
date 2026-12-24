{
  lib,
  buildNpmPackage,
  fetchFromGitHub,
  nix-update-script,
  writableTmpDirAsHomeHook,
  ripgrep,
  fd,
  makeBinaryWrapper,
  stdenvNoCC,
  loginModelWorkaround ? false,
}:
buildNpmPackage (finalAttrs: {
  pname = "pi-coding-agent";
  version = "1.11.0";

  src = fetchFromGitHub {
    owner = "earendil-works";
    repo = "pi";
    tag = "v${finalAttrs.version}";
    hash = "sha256-mpYCgSricM4sIPjjlb88CszuQAwZXpFoWERLAKnA3MI=";
  };

  # D201 / earendil-works/pi#7319 (+ PR #7324, auto-closed, not merged):
  # OAuth force-refresh + single pre-content 401 retry in Models.stream.
  # Upstream closed the issue with a live-storage read, not an HTTP 401 retry.
  # Drop when a released pi version includes the equivalent retry.
  #
  # earendil-works/pi#10002 (+ PR #10050, closed, not merged):
  # Capture non-renderer writes to process.stdout/process.stderr while
  # ProcessTerminal owns the terminal (extension console output no longer
  # garbles the interactive TUI) and surface them through pi-captured-output.log
  # plus a chat entry. This is PR #10050 (source files only) cherry-picked onto
  # the pinned tag; drop when a released pi version includes it.
  #
  # Settings write errors (e.g. EROFS on the home-manager store-symlinked
  # settings.json) are only queued for drainErrors(), which interactive mode
  # never calls after startup: the change looks applied but is silently not
  # persisted. SettingsManager.onWriteError + an interactive-mode listener
  # report each failed save in the chat (earendil-works/pi#10168, PR #10437).
  # Drop when a released pi version includes it.
  #
  # earendil-works/pi#10601 (re-filed from #9595, bot-closed unreviewed; PR
  # #10600, closed, not merged): agent-level retry honors server Retry-After /
  # retry-after-ms delays — AssistantMessage.retryAfterMs raises the
  # per-attempt delay floor, clamped by maxAgentDelayMs.
  # Drop when a released pi version includes it.
  #
  # Widgets could not be placed on the editor's border lines (where the working
  # indicator shows) without replacing the whole editor: earendil-works/pi#10602
  # (PR, open, not merged) adds setWidget border placements (borderTopLeft,
  # borderTopRight, borderBottomLeft, borderBottomRight) with mouse dispatch to
  # border content. This is PR #10602 cherry-picked onto the pinned tag; drop
  # when a released pi version includes it.
  # Hiding or rearranging parts of the built-in footer required replacing it
  # wholesale: earendil-works/pi#10614 (issue #10612, PR open, not merged) adds
  # setFooterOptions({ compact, showModelSuffix }) for the built-in footer. This
  # is PR #10614 applied on top of the border-widgets patch; drop when a
  # released pi version includes it.
  patches = [
    ./patches/context-file-names.patch
    ./patches/read-only-project-trust.patch
    ./patches/oauth-refresh-on-401.patch
    ./patches/captured-terminal-output.patch
    ./patches/surface-settings-write-errors.patch
    ./patches/agent-retry-after-delays.patch
    ./patches/border-widgets.patch
    # Keep border badges clickable around opted-in custom views, with stale
    # hit targets revoked on widget replacement and dialog transitions.
    ./patches/clickable-border-widgets.patch
    ./patches/footer-options.patch
    # Retain accepted extension messages across flush failures/cancellation;
    # allow subagent lifecycle notices to resume their governor safely. A
    # retained wake never starts a run while a prompt is being prepared (that
    # prompt would be rejected as concurrent); the prompt's run satisfies it.
    # Only abort() cancels retained wakes; clearQueue() clears user input only.
    ./patches/retained-custom-message-ingress.patch
    ./patches/border-gesture-lifecycle.patch
    # Opt-in main-screen mouse routing; native terminal selection remains the default.
    # Keep mutable component output working in both renderers. Only known
    # immutable arrays (container joins and frozen output) can skip comparison.
    ./patches/regular-mode-mouse.patch
    ./patches/main-screen-shrink-viewport.patch
    ./patches/regular-retained-viewport.patch
    ./patches/widget-registration-lifetimes.patch
    ./patches/fullscreen-capture-validity.patch
    ./patches/extension-editor-paging.patch
    ./patches/legacy-page-input.patch
    # Portable token-limit discovery without registering a native provider implementation.
    ./patches/model-metadata-overlay.patch
    # Pi #10781 / #11202: summaries inherit the effective Agent transport;
    # failed Codex auto summaries retry on SSE without changing ordinary sockets.
    # Backported from denispol/pi@04bab8e2 (building on ioki-smore/pi@61577508),
    # excluding its unrelated endpoint-affinity changes. Drop when released upstream.
    ./patches/compaction-transport-setting.patch
    ./patches/compaction-codex-sse-recovery.patch
    # Widgets of one placement were shown in registration order, so border
    # badges changed places whenever one was republished and started in the
    # order their extensions happened to initialise. setWidget takes `order`;
    # equal orders keep first-set order across replacement.
    ./patches/widget-order.patch
    # Compaction that terminates on long sessions. Ours, not upstream; design in
    # docs/drafts/20261203-1150-compaction-bounds.md. A summary request had no
    # size limit and ran at the session's thinking level; a summary cut off at
    # the model's output limit was discarded and the same request was issued
    # again at every turn boundary. Parts, each to drop when a released pi
    # version has its equivalent:
    # - compaction.summaryTokens, a size limit stated in the summary prompts,
    #   which also replaces the "PRESERVE all existing information" rule of a
    #   repeated compaction: when upstream bounds the summary;
    # - compaction.thinkingLevel for summary requests: when upstream has such a
    #   setting or a separate model for summaries (pi #7553);
    # - one stricter retry of a summary that stops with `length`: when upstream
    #   retries or shortens a cut-off summary;
    # - back-off after a failed automatic threshold compaction: when upstream
    #   no longer repeats a failed compaction at every turn boundary;
    # - usage and stopReason on the failure events, lengthRetries on success,
    #   the compaction_settings event and ctx.getCompactionSettings(): when the
    #   ponygirls-compaction extension no longer needs them or upstream offers
    #   the same.
    ./patches/compaction-summary-bounds.patch
    ./patches/compaction-tool-sources.patch
    # What Pi itself costs per turn boundary and per projection on a long
    # session: work that grows with the branch and was repeated at every
    # boundary handler and every projection. Two independent patches with their
    # tests, ours, not upstream; the measurements (a journal of 29,920 entries),
    # the related upstream issue and what a submission upstream needs are in
    # docs/drafts/20261204-1830-pi-upstream-session-cost.md. A third change, a
    # cheaper copy of the `context` event, is not applied: the draft says why,
    # and keeps it beside it under not-applied/. Each of the two can be dropped
    # on its own when a released pi version has its equivalent (both are
    # offered upstream as https://github.com/earendil-works/pi/pull/12837):
    # - boundary-preview-without-drafts: `turn_end` and `agent_before_settle`
    #   built a second SessionManager from the whole branch for every handler,
    #   also when no entry was proposed. Without proposed entries, and with a
    #   leaf id that is null or the non-empty id of an indexed entry, the
    #   preview is the session's own projection; in every other case the second
    #   manager is built as before.
    # - session-leaf-path: getBranch() and buildSessionProjection() walked the
    #   tree from the leaf by id on every call (the projection twice, after
    #   copying the journal). SessionManager keeps the path from a root to its
    #   leaf and extends it on append; a path that does not start at a root is
    #   not kept, and a leaf id that is neither null nor the non-empty id of an
    #   indexed entry is projected by the original code.
    ./patches/boundary-preview-without-drafts.patch
    ./patches/session-leaf-path.patch
    # Resolve scoped prompt cache options before provider dispatch and warming.
    ./patches/prompt-cache-request-options.patch
    # Extensions could not move the fullscreen transcript: ctx.ui.revealEntry(entryId)
    # scrolls it to the user message of a session entry (the inbox's answers jump to
    # the question they answer). Local, not filed upstream.
    ./patches/reveal-entry.patch
    # Give opted-in extension panes a fixed terminal-sized root without displacing nested dialogs.
    ./patches/fullscreen-extension-dialog.patch
    # Keep the input dock and status rows available while those dialogs are open.
    ./patches/fullscreen-dock-focus.patch
  ] ++ lib.optional loginModelWorkaround ./patches/startup-model-refresh.patch;

  npmDepsHash = "sha256-ehyKZrAkc15DEhNZhLSx3PkvmBmXBFTxPlAeWEX9iX8=";

  # The provider model catalog (packages/ai/src/providers/data/) is generated by
  # a network fetch and is gitignored upstream. Vendor a snapshot generated
  # from the pinned source revision's catalog tooling.
  # To refresh: in a pi checkout at the pinned revision run
  # `npm ci --ignore-scripts && npm run hydrate-model-data --workspace=packages/ai`,
  # then replace model-data/ with packages/ai/src/providers/data/, including
  # its hidden manifest. Recheck https://docs.together.ai/docs/serverless-models:
  # as of 2026-12-24, together.json needs contextWindow 1000000 (not 1048576)
  # for deepseek-ai/DeepSeek-V4.1-Flash-1214 and its -fast route only; -spot
  # stays at 1048576. Update .manifest.json files["together.json"] with the
  # file's SHA-256 hex digest and run `npm run check:model-data -w packages/ai`.
  preConfigure = ''
    mkdir -p packages/ai/src/providers/data
    cp -r ${./model-data}/. packages/ai/src/providers/data
  '';

  npmWorkspace = "packages/coding-agent";

  # Skip native module rebuild for unneeded workspaces
  npmRebuildFlags = [ "--ignore-scripts" ];

  nativeBuildInputs = [
    makeBinaryWrapper
  ];

  # Build workspace dependencies in order, then the coding-agent.
  # Invoke tsc directly for workspace deps to skip pi-ai's generate-models
  # script (network); the catalog is supplied via model-data above.
  buildPhase = ''
    runHook preBuild

    npx tsc -p packages/telemetry/tsconfig.build.json
    npx tsc -p packages/schema/tsconfig.build.json
    npx tsc -p packages/chord/tsconfig.build.json
    npx tsc -p packages/tui/tsconfig.build.json
    npx tsc -p packages/codemode/tsconfig.build.json
    npx tsc -p packages/mcp/tsconfig.build.json
    npx tsc -p packages/ai/tsconfig.build.json
    npx tsc -p packages/durable/tsconfig.build.json
    npx tsc -p packages/env/tsconfig.build.json
    npx tsc -p packages/agent/tsconfig.build.json
    npm run build --workspace=packages/coding-agent

    runHook postBuild
  '';

  doCheck = true;
  __darwinAllowLocalNetworking = true;
  checkPhase = ''
    runHook preCheck
    printf '%s\n' '{"extends":"./tsconfig.json","include":["packages/*/src/**/*","packages/ai/test/openai-codex-stream.test.ts","packages/ai/test/pi-messages.test.ts","packages/coding-agent/test/captured-terminal-output.test.ts","packages/coding-agent/test/retained-custom-message-ingress.test.ts","packages/coding-agent/test/sdk-stream-options.test.ts",${lib.optionalString loginModelWorkaround ''"packages/coding-agent/test/model-runtime-startup.test.ts",''}"packages/coding-agent/test/compaction-codex-transport.test.ts","packages/coding-agent/test/compaction-codex-transport-wire.test.ts","packages/coding-agent/test/compaction-bounds-backoff.test.ts","packages/coding-agent/test/compaction-bounds-events.test.ts","packages/coding-agent/test/compaction-bounds-interactive.test.ts","packages/coding-agent/test/compaction-bounds-prompts.test.ts","packages/coding-agent/test/compaction-bounds-retry.test.ts","packages/coding-agent/test/compaction-bounds-settings.test.ts","packages/coding-agent/test/suite/agent-session-boundary-preview.test.ts","packages/coding-agent/test/session-manager/leaf-path.test.ts"]}' > tsconfig.compaction-backport.json
    ./node_modules/.bin/tsc --noEmit -p tsconfig.compaction-backport.json
    (cd packages/ai && ../../node_modules/.bin/vitest run \
      test/openai-codex-stream.test.ts \
      test/openai-codex-oauth.test.ts \
      test/pi-messages.test.ts \
      test/retry.test.ts \
      test/provider-retry.test.ts \
      test/error-body.test.ts)
    (cd packages/coding-agent && ../../node_modules/.bin/vitest run \
      test/chat-viewport.test.ts \
      test/reveal-entry.test.ts \
      test/custom-editor-border-content.test.ts \
      test/custom-editor-border-gesture.test.ts \
      test/custom-editor-border-registration.test.ts \
      test/interactive-mode-widget-placement.test.ts \
      test/interactive-widget-reconciliation.test.ts \
      test/interactive-mode-extension-dialogs.test.ts \
      test/fullscreen-extension-dialog.test.ts \
      test/extension-editor-paging.test.ts \
      test/interactive-mode-status.test.ts \
      test/interactive-retained-viewport.test.ts \
      test/interactive-tui.test.ts \
      test/regular-mouse-settings.test.ts \
      test/config-schemas.test.ts \
      test/model-registry.test.ts \
      test/model-runtime-*.test.ts \
      test/agent-session-dynamic-provider.test.ts \
      test/sdk-stream-options.test.ts \
      test/system-prompt.test.ts \
      test/compaction*.test.ts \
      test/agent-session-auto-compaction-queue.test.ts \
      test/branch-summarization.test.ts \
      test/branch-summary-extensions.test.ts \
      test/captured-terminal-output.test.ts \
      test/retained-custom-message-ingress.test.ts \
      test/settings-manager-compaction.test.ts \
      test/settings-manager.test.ts \
      test/interactive-mode-compaction.test.ts \
      test/agent-session-retry.test.ts \
      test/extensions-runner.test.ts \
      test/suite/agent-session-boundary-preview.test.ts \
      test/suite/regressions/9789-context-handler-system-messages.test.ts \
      test/session-context-edit.test.ts \
      test/session-manager/)
    node --test \
      packages/tui/test/bounded-v-stack.test.ts \
      packages/tui/test/tui-alt-screen-capture.test.ts \
      packages/tui/test/tui-alt-screen-gesture.test.ts \
      packages/tui/test/tui-alt-screen-validity.test.ts \
      packages/tui/test/mouse-validity-gc.test.ts \
      packages/tui/test/container.test.ts \
      packages/tui/test/cursor-position.test.ts \
      packages/tui/test/tui-main-screen-mouse.test.ts \
      packages/tui/test/tui-render.test.ts \
      packages/tui/test/stdin-buffer.test.ts \
      packages/tui/test/terminal.test.ts
    runHook postCheck
  '';

  dontNpmPrune = true;

  preInstall = ''
    npm prune --omit=dev --no-save
  '';

  # npm workspace symlinks in the output point into packages/ which
  # doesn't exist there. Replace runtime deps with built content and
  # delete the rest.
  postInstall = ''
    local nm="$out/lib/node_modules/pi-monorepo/node_modules"

    # Replace workspace deps needed at runtime with real copies. Durable
    # and env are built for source checks but are outside the runtime graph.
    for ws in @earendil-works/chord:packages/chord \
              @earendil-works/pi-ai:packages/ai \
              @earendil-works/pi-agent-core:packages/agent \
              @earendil-works/pi-codemode:packages/codemode \
              @earendil-works/pi-mcp:packages/mcp \
              @earendil-works/pi-telemetry:packages/telemetry \
              @earendil-works/pi-schema:packages/schema \
              @earendil-works/pi-tui:packages/tui; do
      IFS=: read -r pkg src <<< "$ws"
      rm "$nm/$pkg"
      cp -r "$src" "$nm/$pkg"
    done

    # Delete remaining workspace symlinks (including the new apps/p2 workspace)
    find "$nm" -type l \( -lname '*/packages/*' -o -lname '*/apps/*' \) -delete

    # Clean up now-dangling .bin symlinks
    find "$nm/.bin" -xtype l -delete
  ''
  + lib.optionalString stdenvNoCC.hostPlatform.isDarwin ''
    # Remove foreign Linux binaries that make audit-tmpdir try to inspect ELF
    # RPATHs with patchelf
    rm -rf \
      "$nm/@anthropic-ai/sandbox-runtime/dist/vendor/seccomp" \
      "$nm/@anthropic-ai/sandbox-runtime/vendor/seccomp"
  '';

  postFixup = ''
    wrapProgram $out/bin/pi --prefix PATH : ${
      lib.makeBinPath [
        ripgrep
        fd
      ]
    } \
      --set-default PI_SKIP_VERSION_CHECK 1 \
      --set-default PI_TELEMETRY 0
  '';

  doInstallCheck = true;
  nativeInstallCheckInputs = [
    writableTmpDirAsHomeHook
  ];
  installCheckPhase = ''
    runHook preInstallCheck
    reported_version=$("$out/bin/pi" --version)
    test "$reported_version" = "${finalAttrs.version}"
    PI_OFFLINE=1 node ${./tests/project-trust-runtime.mjs} "$out/lib/node_modules/pi-monorepo"
    PI_OFFLINE=1 node ${./tests/compaction-transport-runtime.mjs} "$out/lib/node_modules/pi-monorepo"
    PI_OFFLINE=1 node ${./tests/compaction-tool-sources.mjs} "$out/lib/node_modules/pi-monorepo"
    PI_OFFLINE=1 node ${./tests/prompt-cache-runtime.mjs} "$out/lib/node_modules/pi-monorepo"
    runHook postInstallCheck
  '';

  passthru.updateScript = nix-update-script { };

  meta = {
    description = "Coding agent CLI with read, bash, edit, write tools and session management";
    homepage = "https://pi.dev/";
    downloadPage = "https://www.npmjs.com/package/@earendil-works/pi-coding-agent";
    changelog = "https://github.com/earendil-works/pi/blob/v${finalAttrs.version}/packages/coding-agent/CHANGELOG.md";
    license = lib.licenses.mit;
    maintainers = with lib.maintainers; [ munksgaard ];
    mainProgram = "pi";
  };
})
