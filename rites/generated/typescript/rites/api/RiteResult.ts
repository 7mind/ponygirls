import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RiteInfo, RiteInfo_JsonCodec, RiteInfo_UEBACodec} from './RiteInfo.js'

export class RiteResult implements BaboonGeneratedLatest {
    private readonly _rite: RiteInfo;

    constructor(rite: RiteInfo) {
        this._rite = rite
    }

    public get rite(): RiteInfo {
        return this._rite;
    }

    public toJSON(): Record<string, unknown> {
        return {
            rite: this._rite
        };
    }

    public with(overrides: {rite?: RiteInfo}): RiteResult {
        return new RiteResult(
            'rite' in overrides ? overrides.rite! : this._rite
        );
    }

    public static fromPlain(obj: {rite: RiteInfo}): RiteResult {
        return new RiteResult(
            obj.rite
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RiteResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RiteResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RiteResult'
    public baboonTypeIdentifier() {
        return RiteResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RiteResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RiteResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RiteResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RiteResult_JsonCodec {
        return RiteResult_JsonCodec.instance
    }
    public static binCodec(): RiteResult_UEBACodec {
        return RiteResult_UEBACodec.instance
    }
}

export class RiteResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RiteResult): unknown {
        if (this !== RiteResult_JsonCodec.lazyInstance.value) {
          return RiteResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "rite": RiteInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.rite),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RiteResult {
        if (this !== RiteResult_JsonCodec .lazyInstance.value) {
            return RiteResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RiteResult (
            RiteInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["rite"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RiteResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RiteResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RiteResult'
    public baboonTypeIdentifier() {
        return RiteResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RiteResult_JsonCodec())
    public static get instance(): RiteResult_JsonCodec {
        return RiteResult_JsonCodec.lazyInstance.value
    }
}

export class RiteResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RiteResult, writer: BaboonBinWriter): void {
        if (this !== RiteResult_UEBACodec.lazyInstance.value) {
            RiteResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                RiteInfo_UEBACodec.instance.encode(ctx, value.rite, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            RiteInfo_UEBACodec.instance.encode(ctx, value.rite, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RiteResult {
        if (this !== RiteResult_UEBACodec .lazyInstance.value) {
            return RiteResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const rite = RiteInfo_UEBACodec.instance.decode(ctx, reader);
        return new RiteResult(
            rite,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RiteResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RiteResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RiteResult'
    public baboonTypeIdentifier() {
        return RiteResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RiteResult_UEBACodec())
    public static get instance(): RiteResult_UEBACodec {
        return RiteResult_UEBACodec.lazyInstance.value
    }
}