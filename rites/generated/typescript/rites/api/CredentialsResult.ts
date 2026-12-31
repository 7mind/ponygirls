import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CredentialInfo, CredentialInfo_JsonCodec, CredentialInfo_UEBACodec} from './CredentialInfo.js'

export class CredentialsResult implements BaboonGeneratedLatest {
    private readonly _items: Array<CredentialInfo>;

    constructor(items: Array<CredentialInfo>) {
        this._items = items
    }

    public get items(): Array<CredentialInfo> {
        return this._items;
    }

    public toJSON(): Record<string, unknown> {
        return {
            items: this._items
        };
    }

    public with(overrides: {items?: Array<CredentialInfo>}): CredentialsResult {
        return new CredentialsResult(
            'items' in overrides ? overrides.items! : this._items
        );
    }

    public static fromPlain(obj: {items: Array<CredentialInfo>}): CredentialsResult {
        return new CredentialsResult(
            obj.items
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return CredentialsResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return CredentialsResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#CredentialsResult'
    public baboonTypeIdentifier() {
        return CredentialsResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return CredentialsResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return CredentialsResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return CredentialsResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): CredentialsResult_JsonCodec {
        return CredentialsResult_JsonCodec.instance
    }
    public static binCodec(): CredentialsResult_UEBACodec {
        return CredentialsResult_UEBACodec.instance
    }
}

export class CredentialsResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CredentialsResult): unknown {
        if (this !== CredentialsResult_JsonCodec.lazyInstance.value) {
          return CredentialsResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "items": Array.from(value.items).map(item => CredentialInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CredentialsResult {
        if (this !== CredentialsResult_JsonCodec .lazyInstance.value) {
            return CredentialsResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CredentialsResult (
            (obj["items"] as unknown[]).map(item => CredentialInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return CredentialsResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return CredentialsResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#CredentialsResult'
    public baboonTypeIdentifier() {
        return CredentialsResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CredentialsResult_JsonCodec())
    public static get instance(): CredentialsResult_JsonCodec {
        return CredentialsResult_JsonCodec.lazyInstance.value
    }
}

export class CredentialsResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CredentialsResult, writer: BaboonBinWriter): void {
        if (this !== CredentialsResult_UEBACodec.lazyInstance.value) {
            CredentialsResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                CredentialInfo_UEBACodec.instance.encode(ctx, item, buffer);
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
                CredentialInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CredentialsResult {
        if (this !== CredentialsResult_UEBACodec .lazyInstance.value) {
            return CredentialsResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const items = Array.from({ length: BinTools.readCount(reader) }, () => CredentialInfo_UEBACodec.instance.decode(ctx, reader));
        return new CredentialsResult(
            items,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return CredentialsResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return CredentialsResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#CredentialsResult'
    public baboonTypeIdentifier() {
        return CredentialsResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CredentialsResult_UEBACodec())
    public static get instance(): CredentialsResult_UEBACodec {
        return CredentialsResult_UEBACodec.lazyInstance.value
    }
}