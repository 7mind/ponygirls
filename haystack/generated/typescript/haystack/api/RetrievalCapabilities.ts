import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RetrievalMode, RetrievalMode_JsonCodec, RetrievalMode_UEBACodec} from './RetrievalMode.js'

export class RetrievalCapabilities implements BaboonGeneratedLatest {
    private readonly _modes: Array<RetrievalMode>;

    constructor(modes: Array<RetrievalMode>) {
        this._modes = modes
    }

    public get modes(): Array<RetrievalMode> {
        return this._modes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            modes: this._modes
        };
    }

    public with(overrides: {modes?: Array<RetrievalMode>}): RetrievalCapabilities {
        return new RetrievalCapabilities(
            'modes' in overrides ? overrides.modes! : this._modes
        );
    }

    public static fromPlain(obj: {modes: Array<RetrievalMode>}): RetrievalCapabilities {
        return new RetrievalCapabilities(
            obj.modes
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrievalCapabilities.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrievalCapabilities.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrievalCapabilities'
    public baboonTypeIdentifier() {
        return RetrievalCapabilities.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return RetrievalCapabilities.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return RetrievalCapabilities.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return RetrievalCapabilities.BaboonMinReaderVersions
    }
    public static jsonCodec(): RetrievalCapabilities_JsonCodec {
        return RetrievalCapabilities_JsonCodec.instance
    }
    public static binCodec(): RetrievalCapabilities_UEBACodec {
        return RetrievalCapabilities_UEBACodec.instance
    }
}

export class RetrievalCapabilities_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RetrievalCapabilities): unknown {
        if (this !== RetrievalCapabilities_JsonCodec.lazyInstance.value) {
          return RetrievalCapabilities_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "modes": Array.from(value.modes).map(item => RetrievalMode_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RetrievalCapabilities {
        if (this !== RetrievalCapabilities_JsonCodec .lazyInstance.value) {
            return RetrievalCapabilities_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RetrievalCapabilities (
            (obj["modes"] as unknown[]).map(item => RetrievalMode_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrievalCapabilities_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrievalCapabilities_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrievalCapabilities'
    public baboonTypeIdentifier() {
        return RetrievalCapabilities_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetrievalCapabilities_JsonCodec())
    public static get instance(): RetrievalCapabilities_JsonCodec {
        return RetrievalCapabilities_JsonCodec.lazyInstance.value
    }
}

export class RetrievalCapabilities_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RetrievalCapabilities, writer: BaboonBinWriter): void {
        if (this !== RetrievalCapabilities_UEBACodec.lazyInstance.value) {
            RetrievalCapabilities_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.modes).length);
            for (const item of value.modes) {
                RetrievalMode_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.modes).length);
            for (const item of value.modes) {
                RetrievalMode_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RetrievalCapabilities {
        if (this !== RetrievalCapabilities_UEBACodec .lazyInstance.value) {
            return RetrievalCapabilities_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const modes = Array.from({ length: BinTools.readCount(reader) }, () => RetrievalMode_UEBACodec.instance.decode(ctx, reader));
        return new RetrievalCapabilities(
            modes,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrievalCapabilities_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrievalCapabilities_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrievalCapabilities'
    public baboonTypeIdentifier() {
        return RetrievalCapabilities_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetrievalCapabilities_UEBACodec())
    public static get instance(): RetrievalCapabilities_UEBACodec {
        return RetrievalCapabilities_UEBACodec.lazyInstance.value
    }
}