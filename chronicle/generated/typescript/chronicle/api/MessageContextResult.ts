import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'
import {ContextExcerpt, ContextExcerpt_JsonCodec, ContextExcerpt_UEBACodec} from './ContextExcerpt.js'
import {PassageSourceSpan, PassageSourceSpan_JsonCodec, PassageSourceSpan_UEBACodec} from './PassageSourceSpan.js'
import {Span, Span_JsonCodec, Span_UEBACodec} from './Span.js'

export class MessageContextResult implements BaboonGeneratedLatest {
    private readonly _sessionId: string;
    private readonly _view: ContentView;
    private readonly _anchor: PassageSourceSpan;
    private readonly _excerpts: Array<ContextExcerpt>;
    private readonly _previous: Span | undefined;
    private readonly _next: Span | undefined;

    constructor(sessionId: string, view: ContentView, anchor: PassageSourceSpan, excerpts: Array<ContextExcerpt>, previous: Span | undefined, next: Span | undefined) {
        this._sessionId = sessionId
        this._view = view
        this._anchor = anchor
        this._excerpts = excerpts
        this._previous = previous
        this._next = next
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get view(): ContentView {
        return this._view;
    }
    public get anchor(): PassageSourceSpan {
        return this._anchor;
    }
    public get excerpts(): Array<ContextExcerpt> {
        return this._excerpts;
    }
    public get previous(): Span | undefined {
        return this._previous;
    }
    public get next(): Span | undefined {
        return this._next;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            view: this._view,
            anchor: this._anchor,
            excerpts: this._excerpts,
            previous: this._previous !== undefined ? this._previous : undefined,
            next: this._next !== undefined ? this._next : undefined
        };
    }

    public with(overrides: {sessionId?: string; view?: ContentView; anchor?: PassageSourceSpan; excerpts?: Array<ContextExcerpt>; previous?: Span | undefined; next?: Span | undefined}): MessageContextResult {
        return new MessageContextResult(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'view' in overrides ? overrides.view! : this._view,
            'anchor' in overrides ? overrides.anchor! : this._anchor,
            'excerpts' in overrides ? overrides.excerpts! : this._excerpts,
            'previous' in overrides ? overrides.previous! : this._previous,
            'next' in overrides ? overrides.next! : this._next
        );
    }

    public static fromPlain(obj: {sessionId: string; view: ContentView; anchor: PassageSourceSpan; excerpts: Array<ContextExcerpt>; previous: Span | undefined; next: Span | undefined}): MessageContextResult {
        return new MessageContextResult(
            obj.sessionId,
            obj.view,
            obj.anchor,
            obj.excerpts,
            obj.previous,
            obj.next
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessageContextResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessageContextResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessageContextResult'
    public baboonTypeIdentifier() {
        return MessageContextResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return MessageContextResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return MessageContextResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return MessageContextResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): MessageContextResult_JsonCodec {
        return MessageContextResult_JsonCodec.instance
    }
    public static binCodec(): MessageContextResult_UEBACodec {
        return MessageContextResult_UEBACodec.instance
    }
}

export class MessageContextResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MessageContextResult): unknown {
        if (this !== MessageContextResult_JsonCodec.lazyInstance.value) {
          return MessageContextResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "anchor": PassageSourceSpan_JsonCodec.instance.encode(BaboonCodecContext.Default, value.anchor),
            "excerpts": Array.from(value.excerpts).map(item => ContextExcerpt_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "previous": value.previous === undefined ? null : Span_JsonCodec.instance.encode(BaboonCodecContext.Default, value.previous),
            "next": value.next === undefined ? null : Span_JsonCodec.instance.encode(BaboonCodecContext.Default, value.next),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MessageContextResult {
        if (this !== MessageContextResult_JsonCodec .lazyInstance.value) {
            return MessageContextResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MessageContextResult (
            obj["sessionId"] as string,
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            PassageSourceSpan_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["anchor"]),
            (obj["excerpts"] as unknown[]).map(item => ContextExcerpt_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["previous"] === undefined || obj["previous"] === null ? undefined : obj["previous"] === undefined || obj["previous"] === null ? undefined : Span_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["previous"]),
            obj["next"] === undefined || obj["next"] === null ? undefined : obj["next"] === undefined || obj["next"] === null ? undefined : Span_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["next"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessageContextResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessageContextResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessageContextResult'
    public baboonTypeIdentifier() {
        return MessageContextResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessageContextResult_JsonCodec())
    public static get instance(): MessageContextResult_JsonCodec {
        return MessageContextResult_JsonCodec.lazyInstance.value
    }
}

export class MessageContextResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: MessageContextResult, writer: BaboonBinWriter): void {
        if (this !== MessageContextResult_UEBACodec.lazyInstance.value) {
            MessageContextResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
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
                PassageSourceSpan_UEBACodec.instance.encode(ctx, value.anchor, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.excerpts).length);
            for (const item of value.excerpts) {
                ContextExcerpt_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.previous === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Span_UEBACodec.instance.encode(ctx, value.previous, buffer);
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
                if (value.next === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Span_UEBACodec.instance.encode(ctx, value.next, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            PassageSourceSpan_UEBACodec.instance.encode(ctx, value.anchor, writer);
            BinTools.writeI32(writer, Array.from(value.excerpts).length);
            for (const item of value.excerpts) {
                ContextExcerpt_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.previous === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Span_UEBACodec.instance.encode(ctx, value.previous, writer);
            }
            if (value.next === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Span_UEBACodec.instance.encode(ctx, value.next, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): MessageContextResult {
        if (this !== MessageContextResult_UEBACodec .lazyInstance.value) {
            return MessageContextResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const anchor = PassageSourceSpan_UEBACodec.instance.decode(ctx, reader);
        const excerpts = Array.from({ length: BinTools.readCount(reader) }, () => ContextExcerpt_UEBACodec.instance.decode(ctx, reader));
        const previous = (!BinTools.readBool(reader) ? undefined : Span_UEBACodec.instance.decode(ctx, reader));
        const next = (!BinTools.readBool(reader) ? undefined : Span_UEBACodec.instance.decode(ctx, reader));
        return new MessageContextResult(
            sessionId,
            view,
            anchor,
            excerpts,
            previous,
            next,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessageContextResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessageContextResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessageContextResult'
    public baboonTypeIdentifier() {
        return MessageContextResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessageContextResult_UEBACodec())
    public static get instance(): MessageContextResult_UEBACodec {
        return MessageContextResult_UEBACodec.lazyInstance.value
    }
}