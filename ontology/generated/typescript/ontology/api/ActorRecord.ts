import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Actor, Actor_JsonCodec, Actor_UEBACodec} from './Actor.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class ActorRecord implements BaboonGeneratedLatest {
    private readonly _ref: Ref;
    private readonly _value: Actor;

    constructor(ref: Ref, value: Actor) {
        this._ref = ref
        this._value = value
    }

    public get ref(): Ref {
        return this._ref;
    }
    public get value(): Actor {
        return this._value;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ref: this._ref,
            value: this._value
        };
    }

    public with(overrides: {ref?: Ref; value?: Actor}): ActorRecord {
        return new ActorRecord(
            'ref' in overrides ? overrides.ref! : this._ref,
            'value' in overrides ? overrides.value! : this._value
        );
    }

    public static fromPlain(obj: {ref: Ref; value: Actor}): ActorRecord {
        return new ActorRecord(
            obj.ref,
            obj.value
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ActorRecord.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ActorRecord.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ActorRecord'
    public baboonTypeIdentifier() {
        return ActorRecord.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ActorRecord.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ActorRecord.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ActorRecord.BaboonMinReaderVersions
    }
    public static jsonCodec(): ActorRecord_JsonCodec {
        return ActorRecord_JsonCodec.instance
    }
    public static binCodec(): ActorRecord_UEBACodec {
        return ActorRecord_UEBACodec.instance
    }
}

export class ActorRecord_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActorRecord): unknown {
        if (this !== ActorRecord_JsonCodec.lazyInstance.value) {
          return ActorRecord_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ref": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.ref),
            "value": Actor_JsonCodec.instance.encode(BaboonCodecContext.Default, value.value),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActorRecord {
        if (this !== ActorRecord_JsonCodec .lazyInstance.value) {
            return ActorRecord_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ActorRecord (
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["ref"]),
            Actor_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["value"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ActorRecord_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ActorRecord_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ActorRecord'
    public baboonTypeIdentifier() {
        return ActorRecord_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActorRecord_JsonCodec())
    public static get instance(): ActorRecord_JsonCodec {
        return ActorRecord_JsonCodec.lazyInstance.value
    }
}

export class ActorRecord_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActorRecord, writer: BaboonBinWriter): void {
        if (this !== ActorRecord_UEBACodec.lazyInstance.value) {
            ActorRecord_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.ref, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Actor_UEBACodec.instance.encode(ctx, value.value, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Ref_UEBACodec.instance.encode(ctx, value.ref, writer);
            Actor_UEBACodec.instance.encode(ctx, value.value, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActorRecord {
        if (this !== ActorRecord_UEBACodec .lazyInstance.value) {
            return ActorRecord_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ref = Ref_UEBACodec.instance.decode(ctx, reader);
        const value = Actor_UEBACodec.instance.decode(ctx, reader);
        return new ActorRecord(
            ref,
            value,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ActorRecord_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ActorRecord_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ActorRecord'
    public baboonTypeIdentifier() {
        return ActorRecord_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActorRecord_UEBACodec())
    public static get instance(): ActorRecord_UEBACodec {
        return ActorRecord_UEBACodec.lazyInstance.value
    }
}