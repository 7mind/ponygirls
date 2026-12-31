import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'
import {PassageSourceSpan, PassageSourceSpan_JsonCodec, PassageSourceSpan_UEBACodec} from './PassageSourceSpan.js'

export class PassageSpansResult implements BaboonGeneratedLatest {
    private readonly _view: ContentView;
    private readonly _passageId: string;
    private readonly _spans: Array<PassageSourceSpan>;
    private readonly _total: bigint;
    private readonly _offset: number;

    constructor(view: ContentView, passageId: string, spans: Array<PassageSourceSpan>, total: bigint, offset: number) {
        this._view = view
        this._passageId = passageId
        this._spans = spans
        this._total = total
        this._offset = offset
    }

    public get view(): ContentView {
        return this._view;
    }
    public get passageId(): string {
        return this._passageId;
    }
    public get spans(): Array<PassageSourceSpan> {
        return this._spans;
    }
    public get total(): bigint {
        return this._total;
    }
    public get offset(): number {
        return this._offset;
    }

    public toJSON(): Record<string, unknown> {
        return {
            view: this._view,
            passageId: this._passageId,
            spans: this._spans,
            total: this._total,
            offset: this._offset
        };
    }

    public with(overrides: {view?: ContentView; passageId?: string; spans?: Array<PassageSourceSpan>; total?: bigint; offset?: number}): PassageSpansResult {
        return new PassageSpansResult(
            'view' in overrides ? overrides.view! : this._view,
            'passageId' in overrides ? overrides.passageId! : this._passageId,
            'spans' in overrides ? overrides.spans! : this._spans,
            'total' in overrides ? overrides.total! : this._total,
            'offset' in overrides ? overrides.offset! : this._offset
        );
    }

    public static fromPlain(obj: {view: ContentView; passageId: string; spans: Array<PassageSourceSpan>; total: bigint; offset: number}): PassageSpansResult {
        return new PassageSpansResult(
            obj.view,
            obj.passageId,
            obj.spans,
            obj.total,
            obj.offset
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageSpansResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageSpansResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageSpansResult'
    public baboonTypeIdentifier() {
        return PassageSpansResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return PassageSpansResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return PassageSpansResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return PassageSpansResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): PassageSpansResult_JsonCodec {
        return PassageSpansResult_JsonCodec.instance
    }
    public static binCodec(): PassageSpansResult_UEBACodec {
        return PassageSpansResult_UEBACodec.instance
    }
}

export class PassageSpansResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PassageSpansResult): unknown {
        if (this !== PassageSpansResult_JsonCodec.lazyInstance.value) {
          return PassageSpansResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "passageId": value.passageId,
            "spans": Array.from(value.spans).map(item => PassageSourceSpan_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "total": value.total.toString(),
            "offset": value.offset,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PassageSpansResult {
        if (this !== PassageSpansResult_JsonCodec .lazyInstance.value) {
            return PassageSpansResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PassageSpansResult (
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            obj["passageId"] as string,
            (obj["spans"] as unknown[]).map(item => PassageSourceSpan_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i64(obj["total"]),
            BaboonJsonDecode.i32(obj["offset"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageSpansResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageSpansResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageSpansResult'
    public baboonTypeIdentifier() {
        return PassageSpansResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassageSpansResult_JsonCodec())
    public static get instance(): PassageSpansResult_JsonCodec {
        return PassageSpansResult_JsonCodec.lazyInstance.value
    }
}

export class PassageSpansResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PassageSpansResult, writer: BaboonBinWriter): void {
        if (this !== PassageSpansResult_UEBACodec.lazyInstance.value) {
            PassageSpansResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeUuid(buffer, value.passageId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.spans).length);
            for (const item of value.spans) {
                PassageSourceSpan_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            BinTools.writeUuid(writer, value.passageId);
            BinTools.writeI32(writer, Array.from(value.spans).length);
            for (const item of value.spans) {
                PassageSourceSpan_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI64(writer, value.total);
            BinTools.writeI32(writer, value.offset);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PassageSpansResult {
        if (this !== PassageSpansResult_UEBACodec .lazyInstance.value) {
            return PassageSpansResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const passageId = BinTools.readUuid(reader);
        const spans = Array.from({ length: BinTools.readCount(reader) }, () => PassageSourceSpan_UEBACodec.instance.decode(ctx, reader));
        const total = BinTools.readI64(reader);
        const offset = BinTools.readI32(reader);
        return new PassageSpansResult(
            view,
            passageId,
            spans,
            total,
            offset,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageSpansResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageSpansResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageSpansResult'
    public baboonTypeIdentifier() {
        return PassageSpansResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassageSpansResult_UEBACodec())
    public static get instance(): PassageSpansResult_UEBACodec {
        return PassageSpansResult_UEBACodec.lazyInstance.value
    }
}