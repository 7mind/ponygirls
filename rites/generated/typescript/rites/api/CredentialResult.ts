import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CredentialInfo, CredentialInfo_JsonCodec, CredentialInfo_UEBACodec} from './CredentialInfo.js'

export class CredentialResult implements BaboonGeneratedLatest {
    private readonly _credential: CredentialInfo;

    constructor(credential: CredentialInfo) {
        this._credential = credential
    }

    public get credential(): CredentialInfo {
        return this._credential;
    }

    public toJSON(): Record<string, unknown> {
        return {
            credential: this._credential
        };
    }

    public with(overrides: {credential?: CredentialInfo}): CredentialResult {
        return new CredentialResult(
            'credential' in overrides ? overrides.credential! : this._credential
        );
    }

    public static fromPlain(obj: {credential: CredentialInfo}): CredentialResult {
        return new CredentialResult(
            obj.credential
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return CredentialResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return CredentialResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#CredentialResult'
    public baboonTypeIdentifier() {
        return CredentialResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return CredentialResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return CredentialResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return CredentialResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): CredentialResult_JsonCodec {
        return CredentialResult_JsonCodec.instance
    }
    public static binCodec(): CredentialResult_UEBACodec {
        return CredentialResult_UEBACodec.instance
    }
}

export class CredentialResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CredentialResult): unknown {
        if (this !== CredentialResult_JsonCodec.lazyInstance.value) {
          return CredentialResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "credential": CredentialInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.credential),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CredentialResult {
        if (this !== CredentialResult_JsonCodec .lazyInstance.value) {
            return CredentialResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CredentialResult (
            CredentialInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["credential"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return CredentialResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return CredentialResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#CredentialResult'
    public baboonTypeIdentifier() {
        return CredentialResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CredentialResult_JsonCodec())
    public static get instance(): CredentialResult_JsonCodec {
        return CredentialResult_JsonCodec.lazyInstance.value
    }
}

export class CredentialResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CredentialResult, writer: BaboonBinWriter): void {
        if (this !== CredentialResult_UEBACodec.lazyInstance.value) {
            CredentialResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                CredentialInfo_UEBACodec.instance.encode(ctx, value.credential, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            CredentialInfo_UEBACodec.instance.encode(ctx, value.credential, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CredentialResult {
        if (this !== CredentialResult_UEBACodec .lazyInstance.value) {
            return CredentialResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const credential = CredentialInfo_UEBACodec.instance.decode(ctx, reader);
        return new CredentialResult(
            credential,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return CredentialResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return CredentialResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#CredentialResult'
    public baboonTypeIdentifier() {
        return CredentialResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CredentialResult_UEBACodec())
    public static get instance(): CredentialResult_UEBACodec {
        return CredentialResult_UEBACodec.lazyInstance.value
    }
}