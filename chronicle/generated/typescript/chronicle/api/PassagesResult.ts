import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'
import {PassageFormat, PassageFormat_JsonCodec, PassageFormat_UEBACodec} from './PassageFormat.js'
import {PassageInfo, PassageInfo_JsonCodec, PassageInfo_UEBACodec} from './PassageInfo.js'

export class PassagesResult implements BaboonGeneratedLatest {
    private readonly _view: ContentView;
    private readonly _format: PassageFormat;
    private readonly _passages: Array<PassageInfo>;
    private readonly _total: bigint;
    private readonly _offset: number;

    constructor(view: ContentView, format: PassageFormat, passages: Array<PassageInfo>, total: bigint, offset: number) {
        this._view = view
        this._format = format
        this._passages = passages
        this._total = total
        this._offset = offset
    }

    public get view(): ContentView {
        return this._view;
    }
    public get format(): PassageFormat {
        return this._format;
    }
    public get passages(): Array<PassageInfo> {
        return this._passages;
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
            format: this._format,
            passages: this._passages,
            total: this._total,
            offset: this._offset
        };
    }

    public with(overrides: {view?: ContentView; format?: PassageFormat; passages?: Array<PassageInfo>; total?: bigint; offset?: number}): PassagesResult {
        return new PassagesResult(
            'view' in overrides ? overrides.view! : this._view,
            'format' in overrides ? overrides.format! : this._format,
            'passages' in overrides ? overrides.passages! : this._passages,
            'total' in overrides ? overrides.total! : this._total,
            'offset' in overrides ? overrides.offset! : this._offset
        );
    }

    public static fromPlain(obj: {view: ContentView; format: PassageFormat; passages: Array<PassageInfo>; total: bigint; offset: number}): PassagesResult {
        return new PassagesResult(
            obj.view,
            obj.format,
            obj.passages,
            obj.total,
            obj.offset
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassagesResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassagesResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassagesResult'
    public baboonTypeIdentifier() {
        return PassagesResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return PassagesResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return PassagesResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return PassagesResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): PassagesResult_JsonCodec {
        return PassagesResult_JsonCodec.instance
    }
    public static binCodec(): PassagesResult_UEBACodec {
        return PassagesResult_UEBACodec.instance
    }
}

export class PassagesResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PassagesResult): unknown {
        if (this !== PassagesResult_JsonCodec.lazyInstance.value) {
          return PassagesResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "format": PassageFormat_JsonCodec.instance.encode(BaboonCodecContext.Default, value.format),
            "passages": Array.from(value.passages).map(item => PassageInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "total": value.total.toString(),
            "offset": value.offset,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PassagesResult {
        if (this !== PassagesResult_JsonCodec .lazyInstance.value) {
            return PassagesResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PassagesResult (
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            PassageFormat_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["format"]),
            (obj["passages"] as unknown[]).map(item => PassageInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i64(obj["total"]),
            BaboonJsonDecode.i32(obj["offset"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassagesResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassagesResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassagesResult'
    public baboonTypeIdentifier() {
        return PassagesResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassagesResult_JsonCodec())
    public static get instance(): PassagesResult_JsonCodec {
        return PassagesResult_JsonCodec.lazyInstance.value
    }
}

export class PassagesResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PassagesResult, writer: BaboonBinWriter): void {
        if (this !== PassagesResult_UEBACodec.lazyInstance.value) {
            PassagesResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                PassageFormat_UEBACodec.instance.encode(ctx, value.format, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.passages).length);
            for (const item of value.passages) {
                PassageInfo_UEBACodec.instance.encode(ctx, item, buffer);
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
            PassageFormat_UEBACodec.instance.encode(ctx, value.format, writer);
            BinTools.writeI32(writer, Array.from(value.passages).length);
            for (const item of value.passages) {
                PassageInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI64(writer, value.total);
            BinTools.writeI32(writer, value.offset);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PassagesResult {
        if (this !== PassagesResult_UEBACodec .lazyInstance.value) {
            return PassagesResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const format = PassageFormat_UEBACodec.instance.decode(ctx, reader);
        const passages = Array.from({ length: BinTools.readCount(reader) }, () => PassageInfo_UEBACodec.instance.decode(ctx, reader));
        const total = BinTools.readI64(reader);
        const offset = BinTools.readI32(reader);
        return new PassagesResult(
            view,
            format,
            passages,
            total,
            offset,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassagesResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassagesResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassagesResult'
    public baboonTypeIdentifier() {
        return PassagesResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassagesResult_UEBACodec())
    public static get instance(): PassagesResult_UEBACodec {
        return PassagesResult_UEBACodec.lazyInstance.value
    }
}