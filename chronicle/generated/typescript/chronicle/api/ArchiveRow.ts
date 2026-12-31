import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'
import {JobInfo, JobInfo_JsonCodec, JobInfo_UEBACodec} from './JobInfo.js'
import {PassageFormat, PassageFormat_JsonCodec, PassageFormat_UEBACodec} from './PassageFormat.js'
import {SessionInfo, SessionInfo_JsonCodec, SessionInfo_UEBACodec} from './SessionInfo.js'

export class ArchiveRow implements BaboonGeneratedLatest {
    private readonly _head: SessionInfo;
    private readonly _publishedView: ContentView | undefined;
    private readonly _matchedView: ContentView | undefined;
    private readonly _lastTimestamp: string | undefined;
    private readonly _messageCount: number;
    private readonly _tags: Array<string>;
    private readonly _headJob: JobInfo | undefined;
    private readonly _publishedFormat: PassageFormat | undefined;

    constructor(head: SessionInfo, publishedView: ContentView | undefined, matchedView: ContentView | undefined, lastTimestamp: string | undefined, messageCount: number, tags: Array<string>, headJob: JobInfo | undefined, publishedFormat: PassageFormat | undefined) {
        this._head = head
        this._publishedView = publishedView
        this._matchedView = matchedView
        this._lastTimestamp = lastTimestamp
        this._messageCount = messageCount
        this._tags = tags
        this._headJob = headJob
        this._publishedFormat = publishedFormat
    }

    public get head(): SessionInfo {
        return this._head;
    }
    public get publishedView(): ContentView | undefined {
        return this._publishedView;
    }
    public get matchedView(): ContentView | undefined {
        return this._matchedView;
    }
    public get lastTimestamp(): string | undefined {
        return this._lastTimestamp;
    }
    public get messageCount(): number {
        return this._messageCount;
    }
    public get tags(): Array<string> {
        return this._tags;
    }
    public get headJob(): JobInfo | undefined {
        return this._headJob;
    }
    public get publishedFormat(): PassageFormat | undefined {
        return this._publishedFormat;
    }

    public toJSON(): Record<string, unknown> {
        return {
            head: this._head,
            publishedView: this._publishedView !== undefined ? this._publishedView : undefined,
            matchedView: this._matchedView !== undefined ? this._matchedView : undefined,
            lastTimestamp: this._lastTimestamp !== undefined ? this._lastTimestamp : undefined,
            messageCount: this._messageCount,
            tags: this._tags,
            headJob: this._headJob !== undefined ? this._headJob : undefined,
            publishedFormat: this._publishedFormat !== undefined ? this._publishedFormat : undefined
        };
    }

    public with(overrides: {head?: SessionInfo; publishedView?: ContentView | undefined; matchedView?: ContentView | undefined; lastTimestamp?: string | undefined; messageCount?: number; tags?: Array<string>; headJob?: JobInfo | undefined; publishedFormat?: PassageFormat | undefined}): ArchiveRow {
        return new ArchiveRow(
            'head' in overrides ? overrides.head! : this._head,
            'publishedView' in overrides ? overrides.publishedView! : this._publishedView,
            'matchedView' in overrides ? overrides.matchedView! : this._matchedView,
            'lastTimestamp' in overrides ? overrides.lastTimestamp! : this._lastTimestamp,
            'messageCount' in overrides ? overrides.messageCount! : this._messageCount,
            'tags' in overrides ? overrides.tags! : this._tags,
            'headJob' in overrides ? overrides.headJob! : this._headJob,
            'publishedFormat' in overrides ? overrides.publishedFormat! : this._publishedFormat
        );
    }

    public static fromPlain(obj: {head: SessionInfo; publishedView: ContentView | undefined; matchedView: ContentView | undefined; lastTimestamp: string | undefined; messageCount: number; tags: Array<string>; headJob: JobInfo | undefined; publishedFormat: PassageFormat | undefined}): ArchiveRow {
        return new ArchiveRow(
            obj.head,
            obj.publishedView,
            obj.matchedView,
            obj.lastTimestamp,
            obj.messageCount,
            obj.tags,
            obj.headJob,
            obj.publishedFormat
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveRow.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveRow.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveRow'
    public baboonTypeIdentifier() {
        return ArchiveRow.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ArchiveRow.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveRow.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ArchiveRow.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveRow_JsonCodec {
        return ArchiveRow_JsonCodec.instance
    }
    public static binCodec(): ArchiveRow_UEBACodec {
        return ArchiveRow_UEBACodec.instance
    }
}

export class ArchiveRow_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveRow): unknown {
        if (this !== ArchiveRow_JsonCodec.lazyInstance.value) {
          return ArchiveRow_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "head": SessionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.head),
            "publishedView": value.publishedView === undefined ? null : ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.publishedView),
            "matchedView": value.matchedView === undefined ? null : ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.matchedView),
            "lastTimestamp": value.lastTimestamp === undefined ? null : value.lastTimestamp,
            "messageCount": value.messageCount,
            "tags": Array.from(value.tags),
            "headJob": value.headJob === undefined ? null : JobInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.headJob),
            "publishedFormat": value.publishedFormat === undefined ? null : PassageFormat_JsonCodec.instance.encode(BaboonCodecContext.Default, value.publishedFormat),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveRow {
        if (this !== ArchiveRow_JsonCodec .lazyInstance.value) {
            return ArchiveRow_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveRow (
            SessionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["head"]),
            obj["publishedView"] === undefined || obj["publishedView"] === null ? undefined : obj["publishedView"] === undefined || obj["publishedView"] === null ? undefined : ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["publishedView"]),
            obj["matchedView"] === undefined || obj["matchedView"] === null ? undefined : obj["matchedView"] === undefined || obj["matchedView"] === null ? undefined : ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["matchedView"]),
            obj["lastTimestamp"] === undefined || obj["lastTimestamp"] === null ? undefined : obj["lastTimestamp"] === undefined || obj["lastTimestamp"] === null ? undefined : obj["lastTimestamp"] as string,
            BaboonJsonDecode.i32(obj["messageCount"]),
            (obj["tags"] as unknown[]).map(item => item as string),
            obj["headJob"] === undefined || obj["headJob"] === null ? undefined : obj["headJob"] === undefined || obj["headJob"] === null ? undefined : JobInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["headJob"]),
            obj["publishedFormat"] === undefined || obj["publishedFormat"] === null ? undefined : obj["publishedFormat"] === undefined || obj["publishedFormat"] === null ? undefined : PassageFormat_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["publishedFormat"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveRow_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveRow_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveRow'
    public baboonTypeIdentifier() {
        return ArchiveRow_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveRow_JsonCodec())
    public static get instance(): ArchiveRow_JsonCodec {
        return ArchiveRow_JsonCodec.lazyInstance.value
    }
}

export class ArchiveRow_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveRow, writer: BaboonBinWriter): void {
        if (this !== ArchiveRow_UEBACodec.lazyInstance.value) {
            ArchiveRow_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SessionInfo_UEBACodec.instance.encode(ctx, value.head, buffer);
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
                if (value.publishedView === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.publishedView, buffer);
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
                if (value.matchedView === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.matchedView, buffer);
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
                if (value.lastTimestamp === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.lastTimestamp);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.messageCount);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(buffer, item);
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
                if (value.headJob === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                JobInfo_UEBACodec.instance.encode(ctx, value.headJob, buffer);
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
                if (value.publishedFormat === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                PassageFormat_UEBACodec.instance.encode(ctx, value.publishedFormat, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SessionInfo_UEBACodec.instance.encode(ctx, value.head, writer);
            if (value.publishedView === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.publishedView, writer);
            }
            if (value.matchedView === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.matchedView, writer);
            }
            if (value.lastTimestamp === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.lastTimestamp);
            }
            BinTools.writeI32(writer, value.messageCount);
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(writer, item);
            }
            if (value.headJob === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                JobInfo_UEBACodec.instance.encode(ctx, value.headJob, writer);
            }
            if (value.publishedFormat === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                PassageFormat_UEBACodec.instance.encode(ctx, value.publishedFormat, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveRow {
        if (this !== ArchiveRow_UEBACodec .lazyInstance.value) {
            return ArchiveRow_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const head = SessionInfo_UEBACodec.instance.decode(ctx, reader);
        const publishedView = (!BinTools.readBool(reader) ? undefined : ContentView_UEBACodec.instance.decode(ctx, reader));
        const matchedView = (!BinTools.readBool(reader) ? undefined : ContentView_UEBACodec.instance.decode(ctx, reader));
        const lastTimestamp = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const messageCount = BinTools.readI32(reader);
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const headJob = (!BinTools.readBool(reader) ? undefined : JobInfo_UEBACodec.instance.decode(ctx, reader));
        const publishedFormat = (!BinTools.readBool(reader) ? undefined : PassageFormat_UEBACodec.instance.decode(ctx, reader));
        return new ArchiveRow(
            head,
            publishedView,
            matchedView,
            lastTimestamp,
            messageCount,
            tags,
            headJob,
            publishedFormat,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveRow_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveRow_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveRow'
    public baboonTypeIdentifier() {
        return ArchiveRow_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveRow_UEBACodec())
    public static get instance(): ArchiveRow_UEBACodec {
        return ArchiveRow_UEBACodec.lazyInstance.value
    }
}