import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { pathToFileURL } from "node:url";

const root = process.argv[2];
assert(root, "Pass the absolute packaged Pi root");
const load = (path) => import(pathToFileURL(join(root, path)).href);
const { createAgentSession, DefaultResourceLoader, ModelRuntime, SessionManager, SettingsManager } = await load(
  "dist/index.js",
);
const { createAssistantMessageEventStream, fauxAssistantMessage, normalizeContext } = await load(
  "node_modules/@earendil-works/pi-ai/dist/index.js",
);

const model = {
  id: "capture-model",
  name: "Capture Model",
  api: "openai-completions",
  provider: "prompt-cache-test",
  baseUrl: "https://capture.invalid/v1",
  reasoning: false,
  input: ["text"],
  cost: { input: 10, output: 50, cacheRead: 0.25, cacheWrite: 12.5 },
  contextWindow: 100_000,
  maxTokens: 4096,
  promptCache: { short: 300, long: 1200 },
};

async function withSession({ extensionFactories, cacheWarming, onRequest }, run) {
  const cwd = mkdtempSync(join(tmpdir(), "pi-prompt-cache-"));
  let session;
  try {
    const modelRuntime = await ModelRuntime.create({
      authPath: join(cwd, "auth.json"),
      modelsPath: null,
      modelsStorePath: join(cwd, "models-store"),
      refreshOnCreate: false,
      allowModelNetwork: false,
    });
    const requests = [];
    modelRuntime.registerProvider(model.provider, {
      api: model.api,
      apiKey: "synthetic",
      baseUrl: model.baseUrl,
      models: [model],
      streamSimple(requestModel, _context, options) {
        const request = {
          model: requestModel,
          cacheRetention: options.cacheRetention,
          warming: options.disableContinuation === true,
          dispatchedAt: Date.now(),
          payload: undefined,
        };
        requests.push(request);
        onRequest?.();
        const stream = createAssistantMessageEventStream();
        void (async () => {
          const payload = { synthetic: true };
          request.payload = (await options.onPayload?.(payload, requestModel)) ?? payload;
          const reply = fauxAssistantMessage("Synthetic reply");
          stream.end({
            ...reply,
            api: requestModel.api,
            provider: requestModel.provider,
            model: requestModel.id,
            usage: { ...reply.usage, cacheRead: 10_000, totalTokens: 10_000 },
          });
        })().catch((error) => {
          stream.end({ ...fauxAssistantMessage(""), stopReason: "error", errorMessage: String(error) });
        });
        return stream;
      },
    });
    const settingsManager = SettingsManager.inMemory({
      cacheWarming,
      compaction: { enabled: false, keepRecentTokens: 1 },
    });
    const resourceLoader = new DefaultResourceLoader({ cwd, agentDir: cwd, settingsManager, extensionFactories });
    await resourceLoader.reload();
    const sessionManager = SessionManager.inMemory(cwd);
    ({ session } = await createAgentSession({
      cwd,
      agentDir: cwd,
      model,
      modelRuntime,
      resourceLoader,
      settingsManager,
      sessionManager,
      noTools: "all",
    }));
    await session.bindExtensions({});
    await run({ session, sessionManager, modelRuntime, requests });
  } finally {
    session?.dispose();
    rmSync(cwd, { recursive: true, force: true });
  }
}

test("last defined retention wins for the actual routed model, before dispatch and payload hooks", async () => {
  const order = [];
  let decisionModel, observed, resolvedAt;
  await withSession({
    onRequest: () => order.push("provider"),
    extensionFactories: [
      (pi) => {
        pi.registerVirtualModel({
          provider: "cache-router",
          id: "auto",
          name: "Auto",
          thinkingLevels: ["off"],
          contextWindow: 100_000,
          route: () => ({ model, thinkingLevel: "off" }),
        });
        pi.on("prompt_cache_retention", () => {
          order.push("first decision");
          return { cacheRetention: "short" };
        });
      },
      (pi) => {
        pi.on("prompt_cache_retention", async (event) => {
          await Promise.resolve();
          order.push("second decision");
          decisionModel = event.model;
          resolvedAt = Date.now();
          return { cacheRetention: "long" };
        });
        pi.on("prompt_cache_retention", () => {
          order.push("abstention");
        });
        pi.on("prompt_cache_request", (event) => {
          order.push("notification");
          observed = event;
          return { cacheRetention: "none" };
        });
        pi.on("before_provider_request", ({ payload }) => {
          order.push("payload");
          return { ...payload, transformed: true };
        });
      },
    ],
  }, async ({ session, modelRuntime, requests }) => {
    await session.setModel(modelRuntime.getModel("cache-router", "auto"));
    await session.prompt("Synthetic question");
    assert.equal(requests.length, 1);
    const [request] = requests;
    assert.equal(request.cacheRetention, "long");
    assert.equal(session.model.provider, "cache-router");
    assert.equal(decisionModel, request.model);
    assert.equal(observed.model, request.model);
    assert.equal(observed.cacheRetention, request.cacheRetention);
    assert(Number.isSafeInteger(observed.startedAt));
    assert(observed.startedAt >= resolvedAt && observed.startedAt <= request.dispatchedAt);
    assert.deepEqual(order, ["first decision", "second decision", "abstention", "notification", "provider", "payload"]);
    assert.deepEqual(request.payload, { synthetic: true, transformed: true });
    assert.equal(session.getLastAssistantText(), "Synthetic reply");
  });
});

for (const answers of [[], [() => undefined]]) {
  test(`unset retention with ${answers.length === 0 ? "no decision listener" : "an abstaining listener"}`, async () => {
    const notified = [];
    await withSession({
      extensionFactories: [(pi) => {
        for (const answer of answers) pi.on("prompt_cache_retention", answer);
        pi.on("prompt_cache_request", (event) => {
          notified.push(event.cacheRetention);
        });
      }],
    }, async ({ session, requests }) => {
      await session.prompt("Synthetic question");
      assert.deepEqual(requests.map((request) => request.cacheRetention), [undefined]);
      assert.deepEqual(notified, [undefined]);
    });
  });
}

test("explicit conversation options bypass the decision, including none", async () => {
  let decisions = 0;
  const notified = [];
  await withSession({
    extensionFactories: [(pi) => {
      pi.on("prompt_cache_retention", () => {
        decisions++;
        return { cacheRetention: "long" };
      });
      pi.on("prompt_cache_request", (event) => {
        notified.push(event.cacheRetention);
      });
    }],
  }, async ({ session, sessionManager, requests }) => {
    for (const cacheRetention of ["short", "none"]) {
      const stream = await session.agent.streamFunction(model, normalizeContext({ messages: [] }), {
        sessionId: sessionManager.getSessionId(),
        cacheRetention,
      });
      assert.equal((await stream.result()).stopReason, "stop");
    }
    assert.equal(decisions, 0);
    assert.deepEqual(requests.map((request) => request.cacheRetention), ["short", "none"]);
    assert.deepEqual(notified, ["short", "none"]);
  });
});

test("summaries and unrelated SDK calls do not run the conversation hooks", async () => {
  const events = [];
  await withSession({
    extensionFactories: [(pi) => {
      pi.on("prompt_cache_retention", () => {
        events.push("decision");
        return { cacheRetention: "long" };
      });
      pi.on("prompt_cache_request", () => {
        events.push("notification");
      });
    }],
  }, async ({ session, sessionManager, modelRuntime, requests }) => {
    await session.prompt("First question");
    const firstAnswer = sessionManager.getLeafId();
    await session.prompt("Second question");
    requests.length = 0;
    events.length = 0;

    const compaction = await session.compact();
    assert.match(compaction.summary, /Synthetic reply/);
    assert(requests.length > 0);
    assert(requests.splice(0).every((request) => request.cacheRetention === "none"));
    const tree = await session.navigateTree(firstAnswer, { summarize: true });
    assert.match(tree.summaryEntry.summary, /Synthetic reply/);
    const context = normalizeContext({ messages: [] });
    const direct = modelRuntime.streamSimple(model, context, { sessionId: sessionManager.getSessionId() });
    assert.equal((await direct.result()).stopReason, "stop");
    const unrelated = await session.agent.streamFunction(model, context, { sessionId: "unrelated" });
    assert.equal((await unrelated.result()).stopReason, "stop");

    assert.deepEqual(requests.map((request) => request.cacheRetention), ["none", undefined, undefined]);
    assert.deepEqual(events, []);
  });
});

test("idle warming reuses the resolved retention without running conversation hooks", { timeout: 5000 }, async (t) => {
  const events = [];
  await withSession({
    cacheWarming: "idle",
    extensionFactories: [(pi) => {
      pi.on("prompt_cache_retention", () => {
        events.push("decision");
        return { cacheRetention: "short" };
      });
      pi.on("prompt_cache_request", () => {
        events.push("notification");
      });
      pi.on("cache_warming_decision", () => {
        events.push("warm");
        return { action: "warm" };
      });
    }],
  }, async ({ session, requests }) => {
    t.mock.timers.enable({ apis: ["Date", "setTimeout"], now: Date.now() });
    const warmed = Promise.withResolvers();
    const unsubscribe = session.subscribe((event) => {
      if (event.type === "entry_appended" && event.entry.type === "usage" && event.entry.kind === "cache_warm") {
        warmed.resolve();
      }
    });
    try {
      await session.prompt("Synthetic question");
      assert.equal(requests[0].cacheRetention, "short");
      const refreshDelayMs = 270_000; // 90% of the fixture model's short TTL.
      assert.equal(session.cacheWarmingStatus.nextWarmAt, Date.now() + refreshDelayMs);
      t.mock.timers.tick(refreshDelayMs - 1);
      assert.equal(requests.length, 1);
      t.mock.timers.tick(1);
      await warmed.promise;
      assert.deepEqual(requests.map((request) => [request.warming, request.cacheRetention]), [
        [false, "short"], [true, "short"],
      ]);
      assert.deepEqual(events, ["decision", "notification", "warm"]);
    } finally {
      unsubscribe();
    }
  });
});
