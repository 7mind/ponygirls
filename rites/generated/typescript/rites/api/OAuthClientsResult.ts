import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {OAuthClientInfo, OAuthClientInfo_JsonCodec, OAuthClientInfo_UEBACodec} from './OAuthClientInfo.js'

export class OAuthClientsResult implements BaboonGeneratedLatest {
    private readonly _items: Array<OAuthClientInfo>;

    constructor(items: Array<OAuthClientInfo>) {
        this._items = items
    }

    public get items(): Array<OAuthClientInfo> {
        return this._items;
    }

    public toJSON(): Record<string, unknown> {
        return {
            items: this._items
        };
    }

    public with(overrides: {items?: Array<OAuthClientInfo>}): OAuthClientsResult {
        return new OAuthClientsResult(
            'items' in overrides ? overrides.items! : this._items
        );
    }

    public static fromPlain(obj: {items: Array<OAuthClientInfo>}): OAuthClientsResult {
        return new OAuthClientsResult(
            obj.items
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return OAuthClientsResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return OAuthClientsResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#OAuthClientsResult'
    public baboonTypeIdentifier() {
        return OAuthClientsResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return OAuthClientsResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return OAuthClientsResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return OAuthClientsResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): OAuthClientsResult_JsonCodec {
        return OAuthClientsResult_JsonCodec.instance
    }
    public static binCodec(): OAuthClientsResult_UEBACodec {
        return OAuthClientsResult_UEBACodec.instance
    }
}

export class OAuthClientsResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: OAuthClientsResult): unknown {
        if (this !== OAuthClientsResult_JsonCodec.lazyInstance.value) {
          return OAuthClientsResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "items": Array.from(value.items).map(item => OAuthClientInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): OAuthClientsResult {
        if (this !== OAuthClientsResult_JsonCodec .lazyInstance.value) {
            return OAuthClientsResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new OAuthClientsResult (
            (obj["items"] as unknown[]).map(item => OAuthClientInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return OAuthClientsResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return OAuthClientsResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#OAuthClientsResult'
    public baboonTypeIdentifier() {
        return OAuthClientsResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OAuthClientsResult_JsonCodec())
    public static get instance(): OAuthClientsResult_JsonCodec {
        return OAuthClientsResult_JsonCodec.lazyInstance.value
    }
}

export class OAuthClientsResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: OAuthClientsResult, writer: BaboonBinWriter): void {
        if (this !== OAuthClientsResult_UEBACodec.lazyInstance.value) {
            OAuthClientsResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                OAuthClientInfo_UEBACodec.instance.encode(ctx, item, buffer);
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
                OAuthClientInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): OAuthClientsResult {
        if (this !== OAuthClientsResult_UEBACodec .lazyInstance.value) {
            return OAuthClientsResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const items = Array.from({ length: BinTools.readCount(reader) }, () => OAuthClientInfo_UEBACodec.instance.decode(ctx, reader));
        return new OAuthClientsResult(
            items,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return OAuthClientsResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return OAuthClientsResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#OAuthClientsResult'
    public baboonTypeIdentifier() {
        return OAuthClientsResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OAuthClientsResult_UEBACodec())
    public static get instance(): OAuthClientsResult_UEBACodec {
        return OAuthClientsResult_UEBACodec.lazyInstance.value
    }
}