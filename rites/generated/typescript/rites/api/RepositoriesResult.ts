import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RepositoryInfo, RepositoryInfo_JsonCodec, RepositoryInfo_UEBACodec} from './RepositoryInfo.js'

export class RepositoriesResult implements BaboonGeneratedLatest {
    private readonly _items: Array<RepositoryInfo>;

    constructor(items: Array<RepositoryInfo>) {
        this._items = items
    }

    public get items(): Array<RepositoryInfo> {
        return this._items;
    }

    public toJSON(): Record<string, unknown> {
        return {
            items: this._items
        };
    }

    public with(overrides: {items?: Array<RepositoryInfo>}): RepositoriesResult {
        return new RepositoriesResult(
            'items' in overrides ? overrides.items! : this._items
        );
    }

    public static fromPlain(obj: {items: Array<RepositoryInfo>}): RepositoriesResult {
        return new RepositoriesResult(
            obj.items
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RepositoriesResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RepositoriesResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RepositoriesResult'
    public baboonTypeIdentifier() {
        return RepositoriesResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RepositoriesResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RepositoriesResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RepositoriesResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RepositoriesResult_JsonCodec {
        return RepositoriesResult_JsonCodec.instance
    }
    public static binCodec(): RepositoriesResult_UEBACodec {
        return RepositoriesResult_UEBACodec.instance
    }
}

export class RepositoriesResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RepositoriesResult): unknown {
        if (this !== RepositoriesResult_JsonCodec.lazyInstance.value) {
          return RepositoriesResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "items": Array.from(value.items).map(item => RepositoryInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RepositoriesResult {
        if (this !== RepositoriesResult_JsonCodec .lazyInstance.value) {
            return RepositoriesResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RepositoriesResult (
            (obj["items"] as unknown[]).map(item => RepositoryInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RepositoriesResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RepositoriesResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RepositoriesResult'
    public baboonTypeIdentifier() {
        return RepositoriesResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RepositoriesResult_JsonCodec())
    public static get instance(): RepositoriesResult_JsonCodec {
        return RepositoriesResult_JsonCodec.lazyInstance.value
    }
}

export class RepositoriesResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RepositoriesResult, writer: BaboonBinWriter): void {
        if (this !== RepositoriesResult_UEBACodec.lazyInstance.value) {
            RepositoriesResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.items).length);
            for (const item of value.items) {
                RepositoryInfo_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.items).length);
            for (const item of value.items) {
                RepositoryInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RepositoriesResult {
        if (this !== RepositoriesResult_UEBACodec .lazyInstance.value) {
            return RepositoriesResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const items = Array.from({ length: BinTools.readCount(reader) }, () => RepositoryInfo_UEBACodec.instance.decode(ctx, reader));
        return new RepositoriesResult(
            items,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RepositoriesResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RepositoriesResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RepositoriesResult'
    public baboonTypeIdentifier() {
        return RepositoriesResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RepositoriesResult_UEBACodec())
    public static get instance(): RepositoriesResult_UEBACodec {
        return RepositoriesResult_UEBACodec.lazyInstance.value
    }
}