import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ArchiveMatchKind, ArchiveMatchKind_JsonCodec, ArchiveMatchKind_UEBACodec} from './ArchiveMatchKind.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'
import {Span, Span_JsonCodec, Span_UEBACodec} from './Span.js'

export class ArchiveSourceMatch implements BaboonGeneratedLatest {
    private readonly _view: ContentView;
    private readonly _span: Span;
    private readonly _kind: ArchiveMatchKind;
    private readonly _operand: string;
    private readonly _summary: string | undefined;

    constructor(view: ContentView, span: Span, kind: ArchiveMatchKind, operand: string, summary: string | undefined) {
        this._view = view
        this._span = span
        this._kind = kind
        this._operand = operand
        this._summary = summary
    }

    public get view(): ContentView {
        return this._view;
    }
    public get span(): Span {
        return this._span;
    }
    public get kind(): ArchiveMatchKind {
        return this._kind;
    }
    public get operand(): string {
        return this._operand;
    }
    public get summary(): string | undefined {
        return this._summary;
    }

    public toJSON(): Record<string, unknown> {
        return {
            view: this._view,
            span: this._span,
            kind: this._kind,
            operand: this._operand,
            summary: this._summary !== undefined ? this._summary : undefined
        };
    }

    public with(overrides: {view?: ContentView; span?: Span; kind?: ArchiveMatchKind; operand?: string; summary?: string | undefined}): ArchiveSourceMatch {
        return new ArchiveSourceMatch(
            'view' in overrides ? overrides.view! : this._view,
            'span' in overrides ? overrides.span! : this._span,
            'kind' in overrides ? overrides.kind! : this._kind,
            'operand' in overrides ? overrides.operand! : this._operand,
            'summary' in overrides ? overrides.summary! : this._summary
        );
    }

    public static fromPlain(obj: {view: ContentView; span: Span; kind: ArchiveMatchKind; operand: string; summary: string | undefined}): ArchiveSourceMatch {
        return new ArchiveSourceMatch(
            obj.view,
            obj.span,
            obj.kind,
            obj.operand,
            obj.summary
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSourceMatch.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSourceMatch.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSourceMatch'
    public baboonTypeIdentifier() {
        return ArchiveSourceMatch.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ArchiveSourceMatch.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveSourceMatch.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ArchiveSourceMatch.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveSourceMatch_JsonCodec {
        return ArchiveSourceMatch_JsonCodec.instance
    }
    public static binCodec(): ArchiveSourceMatch_UEBACodec {
        return ArchiveSourceMatch_UEBACodec.instance
    }
}

export class ArchiveSourceMatch_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveSourceMatch): unknown {
        if (this !== ArchiveSourceMatch_JsonCodec.lazyInstance.value) {
          return ArchiveSourceMatch_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "span": Span_JsonCodec.instance.encode(BaboonCodecContext.Default, value.span),
            "kind": ArchiveMatchKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "operand": value.operand,
            "summary": value.summary === undefined ? null : value.summary,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveSourceMatch {
        if (this !== ArchiveSourceMatch_JsonCodec .lazyInstance.value) {
            return ArchiveSourceMatch_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveSourceMatch (
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            Span_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["span"]),
            ArchiveMatchKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            obj["operand"] as string,
            obj["summary"] === undefined || obj["summary"] === null ? undefined : obj["summary"] === undefined || obj["summary"] === null ? undefined : obj["summary"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSourceMatch_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSourceMatch_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSourceMatch'
    public baboonTypeIdentifier() {
        return ArchiveSourceMatch_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveSourceMatch_JsonCodec())
    public static get instance(): ArchiveSourceMatch_JsonCodec {
        return ArchiveSourceMatch_JsonCodec.lazyInstance.value
    }
}

export class ArchiveSourceMatch_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveSourceMatch, writer: BaboonBinWriter): void {
        if (this !== ArchiveSourceMatch_UEBACodec.lazyInstance.value) {
            ArchiveSourceMatch_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
                Span_UEBACodec.instance.encode(ctx, value.span, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                ArchiveMatchKind_UEBACodec.instance.encode(ctx, value.kind, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.operand);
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
                if (value.summary === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.summary);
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
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            Span_UEBACodec.instance.encode(ctx, value.span, writer);
            ArchiveMatchKind_UEBACodec.instance.encode(ctx, value.kind, writer);
            BinTools.writeString(writer, value.operand);
            if (value.summary === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.summary);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveSourceMatch {
        if (this !== ArchiveSourceMatch_UEBACodec .lazyInstance.value) {
            return ArchiveSourceMatch_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const span = Span_UEBACodec.instance.decode(ctx, reader);
        const kind = ArchiveMatchKind_UEBACodec.instance.decode(ctx, reader);
        const operand = BinTools.readString(reader);
        const summary = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ArchiveSourceMatch(
            view,
            span,
            kind,
            operand,
            summary,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSourceMatch_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSourceMatch_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSourceMatch'
    public baboonTypeIdentifier() {
        return ArchiveSourceMatch_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveSourceMatch_UEBACodec())
    public static get instance(): ArchiveSourceMatch_UEBACodec {
        return ArchiveSourceMatch_UEBACodec.lazyInstance.value
    }
}