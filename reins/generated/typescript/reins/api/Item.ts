import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {Activity, Activity_JsonCodec} from './Activity.js'
import {Content, Content_JsonCodec} from './Content.js'
import {Summary, Summary_JsonCodec} from './Summary.js'

export class Item implements BaboonGeneratedLatest {
    private readonly _summary: Summary;
    private readonly _title: string;
    private readonly _context: string;
    private readonly _sessionId: string;
    private readonly _blocker: string | undefined;
    private readonly _content: Content;
    private readonly _activity: Array<Activity>;
    private readonly _nextActivityOffset: number | undefined;

    constructor(summary: Summary, title: string, context: string, sessionId: string, blocker: string | undefined, content: Content, activity: Array<Activity>, nextActivityOffset: number | undefined) {
        this._summary = summary
        this._title = title
        this._context = context
        this._sessionId = sessionId
        this._blocker = blocker
        this._content = content
        this._activity = activity
        this._nextActivityOffset = nextActivityOffset
    }

    public get summary(): Summary {
        return this._summary;
    }
    public get title(): string {
        return this._title;
    }
    public get context(): string {
        return this._context;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get blocker(): string | undefined {
        return this._blocker;
    }
    public get content(): Content {
        return this._content;
    }
    public get activity(): Array<Activity> {
        return this._activity;
    }
    public get nextActivityOffset(): number | undefined {
        return this._nextActivityOffset;
    }

    public toJSON(): Record<string, unknown> {
        return {
            summary: this._summary,
            title: this._title,
            context: this._context,
            sessionId: this._sessionId,
            blocker: this._blocker !== undefined ? this._blocker : undefined,
            content: this._content,
            activity: this._activity,
            nextActivityOffset: this._nextActivityOffset !== undefined ? this._nextActivityOffset : undefined
        };
    }

    public with(overrides: {summary?: Summary; title?: string; context?: string; sessionId?: string; blocker?: string | undefined; content?: Content; activity?: Array<Activity>; nextActivityOffset?: number | undefined}): Item {
        return new Item(
            'summary' in overrides ? overrides.summary! : this._summary,
            'title' in overrides ? overrides.title! : this._title,
            'context' in overrides ? overrides.context! : this._context,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'blocker' in overrides ? overrides.blocker! : this._blocker,
            'content' in overrides ? overrides.content! : this._content,
            'activity' in overrides ? overrides.activity! : this._activity,
            'nextActivityOffset' in overrides ? overrides.nextActivityOffset! : this._nextActivityOffset
        );
    }

    public static fromPlain(obj: {summary: Summary; title: string; context: string; sessionId: string; blocker: string | undefined; content: Content; activity: Array<Activity>; nextActivityOffset: number | undefined}): Item {
        return new Item(
            obj.summary,
            obj.title,
            obj.context,
            obj.sessionId,
            obj.blocker,
            obj.content,
            obj.activity,
            obj.nextActivityOffset
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Item.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Item.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Item'
    public baboonTypeIdentifier() {
        return Item.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Item.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Item.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Item.BaboonMinReaderVersions
    }
    public static jsonCodec(): Item_JsonCodec {
        return Item_JsonCodec.instance
    }
}

export class Item_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Item): unknown {
        if (this !== Item_JsonCodec.lazyInstance.value) {
          return Item_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "summary": Summary_JsonCodec.instance.encode(BaboonCodecContext.Default, value.summary),
            "title": value.title,
            "context": value.context,
            "sessionId": value.sessionId,
            "blocker": value.blocker === undefined ? null : value.blocker,
            "content": Content_JsonCodec.instance.encode(BaboonCodecContext.Default, value.content),
            "activity": Array.from(value.activity).map(item => Activity_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "nextActivityOffset": value.nextActivityOffset === undefined ? null : value.nextActivityOffset,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Item {
        if (this !== Item_JsonCodec .lazyInstance.value) {
            return Item_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Item (
            Summary_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["summary"]),
            obj["title"] as string,
            obj["context"] as string,
            obj["sessionId"] as string,
            obj["blocker"] === undefined || obj["blocker"] === null ? undefined : obj["blocker"] === undefined || obj["blocker"] === null ? undefined : obj["blocker"] as string,
            Content_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["content"]),
            (obj["activity"] as unknown[]).map(item => Activity_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["nextActivityOffset"] === undefined || obj["nextActivityOffset"] === null ? undefined : obj["nextActivityOffset"] === undefined || obj["nextActivityOffset"] === null ? undefined : obj["nextActivityOffset"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Item_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Item_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Item'
    public baboonTypeIdentifier() {
        return Item_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Item_JsonCodec())
    public static get instance(): Item_JsonCodec {
        return Item_JsonCodec.lazyInstance.value
    }
}