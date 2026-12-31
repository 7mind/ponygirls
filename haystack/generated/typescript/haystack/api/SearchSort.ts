import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class SearchSort implements BaboonGeneratedLatest {
    private readonly _field: string;
    private readonly _direction: string;

    constructor(field: string, direction: string) {
        this._field = field
        this._direction = direction
    }

    public get field(): string {
        return this._field;
    }
    public get direction(): string {
        return this._direction;
    }

    public toJSON(): Record<string, unknown> {
        return {
            field: this._field,
            direction: this._direction
        };
    }

    public with(overrides: {field?: string; direction?: string}): SearchSort {
        return new SearchSort(
            'field' in overrides ? overrides.field! : this._field,
            'direction' in overrides ? overrides.direction! : this._direction
        );
    }

    public static fromPlain(obj: {field: string; direction: string}): SearchSort {
        return new SearchSort(
            obj.field,
            obj.direction
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchSort.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return SearchSort.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#SearchSort'
    public baboonTypeIdentifier() {
        return SearchSort.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SearchSort.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SearchSort.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SearchSort.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchSort_JsonCodec {
        return SearchSort_JsonCodec.instance
    }
    public static binCodec(): SearchSort_UEBACodec {
        return SearchSort_UEBACodec.instance
    }
}

export class SearchSort_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchSort): unknown {
        if (this !== SearchSort_JsonCodec.lazyInstance.value) {
          return SearchSort_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "field": value.field,
            "direction": value.direction,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchSort {
        if (this !== SearchSort_JsonCodec .lazyInstance.value) {
            return SearchSort_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchSort (
            obj["field"] as string,
            obj["direction"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchSort_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return SearchSort_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#SearchSort'
    public baboonTypeIdentifier() {
        return SearchSort_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchSort_JsonCodec())
    public static get instance(): SearchSort_JsonCodec {
        return SearchSort_JsonCodec.lazyInstance.value
    }
}

export class SearchSort_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchSort, writer: BaboonBinWriter): void {
        if (this !== SearchSort_UEBACodec.lazyInstance.value) {
            SearchSort_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.field);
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
                BinTools.writeString(buffer, value.direction);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.field);
            BinTools.writeString(writer, value.direction);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchSort {
        if (this !== SearchSort_UEBACodec .lazyInstance.value) {
            return SearchSort_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const field = BinTools.readString(reader);
        const direction = BinTools.readString(reader);
        return new SearchSort(
            field,
            direction,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchSort_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return SearchSort_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#SearchSort'
    public baboonTypeIdentifier() {
        return SearchSort_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchSort_UEBACodec())
    public static get instance(): SearchSort_UEBACodec {
        return SearchSort_UEBACodec.lazyInstance.value
    }
}