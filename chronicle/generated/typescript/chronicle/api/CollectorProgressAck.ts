import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class CollectorProgressAck implements BaboonGeneratedLatest {
    private readonly _sequence: bigint;
    private readonly _accepted: boolean;

    constructor(sequence: bigint, accepted: boolean) {
        this._sequence = sequence
        this._accepted = accepted
    }

    public get sequence(): bigint {
        return this._sequence;
    }
    public get accepted(): boolean {
        return this._accepted;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sequence: this._sequence,
            accepted: this._accepted
        };
    }

    public with(overrides: {sequence?: bigint; accepted?: boolean}): CollectorProgressAck {
        return new CollectorProgressAck(
            'sequence' in overrides ? overrides.sequence! : this._sequence,
            'accepted' in overrides ? overrides.accepted! : this._accepted
        );
    }

    public static fromPlain(obj: {sequence: bigint; accepted: boolean}): CollectorProgressAck {
        return new CollectorProgressAck(
            obj.sequence,
            obj.accepted
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorProgressAck.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorProgressAck.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorProgressAck'
    public baboonTypeIdentifier() {
        return CollectorProgressAck.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return CollectorProgressAck.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return CollectorProgressAck.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return CollectorProgressAck.BaboonMinReaderVersions
    }
    public static jsonCodec(): CollectorProgressAck_JsonCodec {
        return CollectorProgressAck_JsonCodec.instance
    }
    public static binCodec(): CollectorProgressAck_UEBACodec {
        return CollectorProgressAck_UEBACodec.instance
    }
}

export class CollectorProgressAck_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CollectorProgressAck): unknown {
        if (this !== CollectorProgressAck_JsonCodec.lazyInstance.value) {
          return CollectorProgressAck_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sequence": value.sequence.toString(),
            "accepted": value.accepted,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CollectorProgressAck {
        if (this !== CollectorProgressAck_JsonCodec .lazyInstance.value) {
            return CollectorProgressAck_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CollectorProgressAck (
            BaboonJsonDecode.i64(obj["sequence"]),
            obj["accepted"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorProgressAck_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorProgressAck_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorProgressAck'
    public baboonTypeIdentifier() {
        return CollectorProgressAck_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorProgressAck_JsonCodec())
    public static get instance(): CollectorProgressAck_JsonCodec {
        return CollectorProgressAck_JsonCodec.lazyInstance.value
    }
}

export class CollectorProgressAck_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CollectorProgressAck, writer: BaboonBinWriter): void {
        if (this !== CollectorProgressAck_UEBACodec.lazyInstance.value) {
            CollectorProgressAck_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.sequence);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.accepted);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.sequence);
            BinTools.writeBool(writer, value.accepted);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CollectorProgressAck {
        if (this !== CollectorProgressAck_UEBACodec .lazyInstance.value) {
            return CollectorProgressAck_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sequence = BinTools.readI64(reader);
        const accepted = BinTools.readBool(reader);
        return new CollectorProgressAck(
            sequence,
            accepted,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorProgressAck_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorProgressAck_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorProgressAck'
    public baboonTypeIdentifier() {
        return CollectorProgressAck_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorProgressAck_UEBACodec())
    public static get instance(): CollectorProgressAck_UEBACodec {
        return CollectorProgressAck_UEBACodec.lazyInstance.value
    }
}