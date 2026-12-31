import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CollectorProgressUpdate, CollectorProgressUpdate_JsonCodec, CollectorProgressUpdate_UEBACodec} from './CollectorProgressUpdate.js'

export class CollectorStatus implements BaboonGeneratedLatest {
    private readonly _report: CollectorProgressUpdate;
    private readonly _receivedAt: string;
    private readonly _stale: boolean;

    constructor(report: CollectorProgressUpdate, receivedAt: string, stale: boolean) {
        this._report = report
        this._receivedAt = receivedAt
        this._stale = stale
    }

    public get report(): CollectorProgressUpdate {
        return this._report;
    }
    public get receivedAt(): string {
        return this._receivedAt;
    }
    public get stale(): boolean {
        return this._stale;
    }

    public toJSON(): Record<string, unknown> {
        return {
            report: this._report,
            receivedAt: this._receivedAt,
            stale: this._stale
        };
    }

    public with(overrides: {report?: CollectorProgressUpdate; receivedAt?: string; stale?: boolean}): CollectorStatus {
        return new CollectorStatus(
            'report' in overrides ? overrides.report! : this._report,
            'receivedAt' in overrides ? overrides.receivedAt! : this._receivedAt,
            'stale' in overrides ? overrides.stale! : this._stale
        );
    }

    public static fromPlain(obj: {report: CollectorProgressUpdate; receivedAt: string; stale: boolean}): CollectorStatus {
        return new CollectorStatus(
            obj.report,
            obj.receivedAt,
            obj.stale
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorStatus'
    public baboonTypeIdentifier() {
        return CollectorStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return CollectorStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return CollectorStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return CollectorStatus.BaboonMinReaderVersions
    }
    public static jsonCodec(): CollectorStatus_JsonCodec {
        return CollectorStatus_JsonCodec.instance
    }
    public static binCodec(): CollectorStatus_UEBACodec {
        return CollectorStatus_UEBACodec.instance
    }
}

export class CollectorStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CollectorStatus): unknown {
        if (this !== CollectorStatus_JsonCodec.lazyInstance.value) {
          return CollectorStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "report": CollectorProgressUpdate_JsonCodec.instance.encode(BaboonCodecContext.Default, value.report),
            "receivedAt": value.receivedAt,
            "stale": value.stale,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CollectorStatus {
        if (this !== CollectorStatus_JsonCodec .lazyInstance.value) {
            return CollectorStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CollectorStatus (
            CollectorProgressUpdate_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["report"]),
            obj["receivedAt"] as string,
            obj["stale"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorStatus'
    public baboonTypeIdentifier() {
        return CollectorStatus_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorStatus_JsonCodec())
    public static get instance(): CollectorStatus_JsonCodec {
        return CollectorStatus_JsonCodec.lazyInstance.value
    }
}

export class CollectorStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CollectorStatus, writer: BaboonBinWriter): void {
        if (this !== CollectorStatus_UEBACodec.lazyInstance.value) {
            CollectorStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                CollectorProgressUpdate_UEBACodec.instance.encode(ctx, value.report, buffer);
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
                BinTools.writeString(buffer, value.receivedAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.stale);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            CollectorProgressUpdate_UEBACodec.instance.encode(ctx, value.report, writer);
            BinTools.writeString(writer, value.receivedAt);
            BinTools.writeBool(writer, value.stale);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CollectorStatus {
        if (this !== CollectorStatus_UEBACodec .lazyInstance.value) {
            return CollectorStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const report = CollectorProgressUpdate_UEBACodec.instance.decode(ctx, reader);
        const receivedAt = BinTools.readString(reader);
        const stale = BinTools.readBool(reader);
        return new CollectorStatus(
            report,
            receivedAt,
            stale,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorStatus'
    public baboonTypeIdentifier() {
        return CollectorStatus_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorStatus_UEBACodec())
    public static get instance(): CollectorStatus_UEBACodec {
        return CollectorStatus_UEBACodec.lazyInstance.value
    }
}