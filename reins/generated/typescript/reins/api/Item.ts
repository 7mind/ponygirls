import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Activity, Activity_JsonCodec, Activity_UEBACodec} from './Activity.js'
import {Content, Content_JsonCodec, Content_UEBACodec} from './Content.js'
import {Summary, Summary_JsonCodec, Summary_UEBACodec} from './Summary.js'

export class Item implements BaboonGeneratedLatest {
    private readonly _summary: Summary;
    private readonly _title: string;
    private readonly _context: string;
    private readonly _blocker: string | undefined;
    private readonly _content: Content;
    private readonly _activity: Array<Activity>;
    private readonly _nextActivityOffset: number | undefined;

    constructor(summary: Summary, title: string, context: string, blocker: string | undefined, content: Content, activity: Array<Activity>, nextActivityOffset: number | undefined) {
        this._summary = summary
        this._title = title
        this._context = context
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
            blocker: this._blocker !== undefined ? this._blocker : undefined,
            content: this._content,
            activity: this._activity,
            nextActivityOffset: this._nextActivityOffset !== undefined ? this._nextActivityOffset : undefined
        };
    }

    public with(overrides: {summary?: Summary; title?: string; context?: string; blocker?: string | undefined; content?: Content; activity?: Array<Activity>; nextActivityOffset?: number | undefined}): Item {
        return new Item(
            'summary' in overrides ? overrides.summary! : this._summary,
            'title' in overrides ? overrides.title! : this._title,
            'context' in overrides ? overrides.context! : this._context,
            'blocker' in overrides ? overrides.blocker! : this._blocker,
            'content' in overrides ? overrides.content! : this._content,
            'activity' in overrides ? overrides.activity! : this._activity,
            'nextActivityOffset' in overrides ? overrides.nextActivityOffset! : this._nextActivityOffset
        );
    }

    public static fromPlain(obj: {summary: Summary; title: string; context: string; blocker: string | undefined; content: Content; activity: Array<Activity>; nextActivityOffset: number | undefined}): Item {
        return new Item(
            obj.summary,
            obj.title,
            obj.context,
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
    public static binCodec(): Item_UEBACodec {
        return Item_UEBACodec.instance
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
            obj["blocker"] === undefined || obj["blocker"] === null ? undefined : obj["blocker"] === undefined || obj["blocker"] === null ? undefined : obj["blocker"] as string,
            Content_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["content"]),
            (obj["activity"] as unknown[]).map(item => Activity_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["nextActivityOffset"] === undefined || obj["nextActivityOffset"] === null ? undefined : obj["nextActivityOffset"] === undefined || obj["nextActivityOffset"] === null ? undefined : BaboonJsonDecode.i32(obj["nextActivityOffset"]),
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

export class Item_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Item, writer: BaboonBinWriter): void {
        if (this !== Item_UEBACodec.lazyInstance.value) {
            Item_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Summary_UEBACodec.instance.encode(ctx, value.summary, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.title);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.context);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.blocker === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.blocker);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Content_UEBACodec.instance.encode(ctx, value.content, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 2)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.activity).length);
            for (const item of value.activity) {
                Activity_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.nextActivityOffset === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.nextActivityOffset);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Summary_UEBACodec.instance.encode(ctx, value.summary, writer);
            BinTools.writeString(writer, value.title);
            BinTools.writeString(writer, value.context);
            if (value.blocker === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.blocker);
            }
            Content_UEBACodec.instance.encode(ctx, value.content, writer);
            BinTools.writeI32(writer, Array.from(value.activity).length);
            for (const item of value.activity) {
                Activity_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.nextActivityOffset === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.nextActivityOffset);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Item {
        if (this !== Item_UEBACodec .lazyInstance.value) {
            return Item_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const summary = Summary_UEBACodec.instance.decode(ctx, reader);
        const title = BinTools.readString(reader);
        const context = BinTools.readString(reader);
        const blocker = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const content = Content_UEBACodec.instance.decode(ctx, reader);
        const activity = Array.from({ length: BinTools.readCount(reader) }, () => Activity_UEBACodec.instance.decode(ctx, reader));
        const nextActivityOffset = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new Item(
            summary,
            title,
            context,
            blocker,
            content,
            activity,
            nextActivityOffset,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Item_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Item_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Item'
    public baboonTypeIdentifier() {
        return Item_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Item_UEBACodec())
    public static get instance(): Item_UEBACodec {
        return Item_UEBACodec.lazyInstance.value
    }
}