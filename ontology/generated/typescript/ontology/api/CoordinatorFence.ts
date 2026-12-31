import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class CoordinatorFence implements BaboonGeneratedLatest {
    private readonly _ownerId: string;
    private readonly _epoch: bigint;

    constructor(ownerId: string, epoch: bigint) {
        this._ownerId = ownerId
        this._epoch = epoch
    }

    public get ownerId(): string {
        return this._ownerId;
    }
    public get epoch(): bigint {
        return this._epoch;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ownerId: this._ownerId,
            epoch: this._epoch
        };
    }

    public with(overrides: {ownerId?: string; epoch?: bigint}): CoordinatorFence {
        return new CoordinatorFence(
            'ownerId' in overrides ? overrides.ownerId! : this._ownerId,
            'epoch' in overrides ? overrides.epoch! : this._epoch
        );
    }

    public static fromPlain(obj: {ownerId: string; epoch: bigint}): CoordinatorFence {
        return new CoordinatorFence(
            obj.ownerId,
            obj.epoch
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CoordinatorFence.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CoordinatorFence.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CoordinatorFence'
    public baboonTypeIdentifier() {
        return CoordinatorFence.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CoordinatorFence.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CoordinatorFence.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CoordinatorFence.BaboonMinReaderVersions
    }
    public static jsonCodec(): CoordinatorFence_JsonCodec {
        return CoordinatorFence_JsonCodec.instance
    }
    public static binCodec(): CoordinatorFence_UEBACodec {
        return CoordinatorFence_UEBACodec.instance
    }
}

export class CoordinatorFence_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CoordinatorFence): unknown {
        if (this !== CoordinatorFence_JsonCodec.lazyInstance.value) {
          return CoordinatorFence_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ownerId": value.ownerId,
            "epoch": value.epoch.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CoordinatorFence {
        if (this !== CoordinatorFence_JsonCodec .lazyInstance.value) {
            return CoordinatorFence_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CoordinatorFence (
            obj["ownerId"] as string,
            BaboonJsonDecode.i64(obj["epoch"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CoordinatorFence_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CoordinatorFence_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CoordinatorFence'
    public baboonTypeIdentifier() {
        return CoordinatorFence_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CoordinatorFence_JsonCodec())
    public static get instance(): CoordinatorFence_JsonCodec {
        return CoordinatorFence_JsonCodec.lazyInstance.value
    }
}

export class CoordinatorFence_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CoordinatorFence, writer: BaboonBinWriter): void {
        if (this !== CoordinatorFence_UEBACodec.lazyInstance.value) {
            CoordinatorFence_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.ownerId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.epoch);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.ownerId);
            BinTools.writeI64(writer, value.epoch);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CoordinatorFence {
        if (this !== CoordinatorFence_UEBACodec .lazyInstance.value) {
            return CoordinatorFence_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ownerId = BinTools.readUuid(reader);
        const epoch = BinTools.readI64(reader);
        return new CoordinatorFence(
            ownerId,
            epoch,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CoordinatorFence_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CoordinatorFence_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CoordinatorFence'
    public baboonTypeIdentifier() {
        return CoordinatorFence_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CoordinatorFence_UEBACodec())
    public static get instance(): CoordinatorFence_UEBACodec {
        return CoordinatorFence_UEBACodec.lazyInstance.value
    }
}