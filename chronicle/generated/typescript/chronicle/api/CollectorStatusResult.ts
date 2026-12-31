import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CollectorStatus, CollectorStatus_JsonCodec, CollectorStatus_UEBACodec} from './CollectorStatus.js'

export class CollectorStatusResult implements BaboonGeneratedLatest {
    private readonly _collectors: Array<CollectorStatus>;

    constructor(collectors: Array<CollectorStatus>) {
        this._collectors = collectors
    }

    public get collectors(): Array<CollectorStatus> {
        return this._collectors;
    }

    public toJSON(): Record<string, unknown> {
        return {
            collectors: this._collectors
        };
    }

    public with(overrides: {collectors?: Array<CollectorStatus>}): CollectorStatusResult {
        return new CollectorStatusResult(
            'collectors' in overrides ? overrides.collectors! : this._collectors
        );
    }

    public static fromPlain(obj: {collectors: Array<CollectorStatus>}): CollectorStatusResult {
        return new CollectorStatusResult(
            obj.collectors
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorStatusResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorStatusResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorStatusResult'
    public baboonTypeIdentifier() {
        return CollectorStatusResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return CollectorStatusResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return CollectorStatusResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return CollectorStatusResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): CollectorStatusResult_JsonCodec {
        return CollectorStatusResult_JsonCodec.instance
    }
    public static binCodec(): CollectorStatusResult_UEBACodec {
        return CollectorStatusResult_UEBACodec.instance
    }
}

export class CollectorStatusResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CollectorStatusResult): unknown {
        if (this !== CollectorStatusResult_JsonCodec.lazyInstance.value) {
          return CollectorStatusResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "collectors": Array.from(value.collectors).map(item => CollectorStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CollectorStatusResult {
        if (this !== CollectorStatusResult_JsonCodec .lazyInstance.value) {
            return CollectorStatusResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CollectorStatusResult (
            (obj["collectors"] as unknown[]).map(item => CollectorStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorStatusResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorStatusResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorStatusResult'
    public baboonTypeIdentifier() {
        return CollectorStatusResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorStatusResult_JsonCodec())
    public static get instance(): CollectorStatusResult_JsonCodec {
        return CollectorStatusResult_JsonCodec.lazyInstance.value
    }
}

export class CollectorStatusResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CollectorStatusResult, writer: BaboonBinWriter): void {
        if (this !== CollectorStatusResult_UEBACodec.lazyInstance.value) {
            CollectorStatusResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.collectors).length);
            for (const item of value.collectors) {
                CollectorStatus_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.collectors).length);
            for (const item of value.collectors) {
                CollectorStatus_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CollectorStatusResult {
        if (this !== CollectorStatusResult_UEBACodec .lazyInstance.value) {
            return CollectorStatusResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const collectors = Array.from({ length: BinTools.readCount(reader) }, () => CollectorStatus_UEBACodec.instance.decode(ctx, reader));
        return new CollectorStatusResult(
            collectors,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorStatusResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorStatusResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorStatusResult'
    public baboonTypeIdentifier() {
        return CollectorStatusResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorStatusResult_UEBACodec())
    public static get instance(): CollectorStatusResult_UEBACodec {
        return CollectorStatusResult_UEBACodec.lazyInstance.value
    }
}