import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class CurationSourcePin implements BaboonGeneratedLatest {
    private readonly _ref: Ref;
    private readonly _frontier: bigint;
    private readonly _digest: string;

    constructor(ref: Ref, frontier: bigint, digest: string) {
        this._ref = ref
        this._frontier = frontier
        this._digest = digest
    }

    public get ref(): Ref {
        return this._ref;
    }
    public get frontier(): bigint {
        return this._frontier;
    }
    public get digest(): string {
        return this._digest;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ref: this._ref,
            frontier: this._frontier,
            digest: this._digest
        };
    }

    public with(overrides: {ref?: Ref; frontier?: bigint; digest?: string}): CurationSourcePin {
        return new CurationSourcePin(
            'ref' in overrides ? overrides.ref! : this._ref,
            'frontier' in overrides ? overrides.frontier! : this._frontier,
            'digest' in overrides ? overrides.digest! : this._digest
        );
    }

    public static fromPlain(obj: {ref: Ref; frontier: bigint; digest: string}): CurationSourcePin {
        return new CurationSourcePin(
            obj.ref,
            obj.frontier,
            obj.digest
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationSourcePin.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationSourcePin.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationSourcePin'
    public baboonTypeIdentifier() {
        return CurationSourcePin.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationSourcePin.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationSourcePin.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationSourcePin.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationSourcePin_JsonCodec {
        return CurationSourcePin_JsonCodec.instance
    }
    public static binCodec(): CurationSourcePin_UEBACodec {
        return CurationSourcePin_UEBACodec.instance
    }
}

export class CurationSourcePin_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationSourcePin): unknown {
        if (this !== CurationSourcePin_JsonCodec.lazyInstance.value) {
          return CurationSourcePin_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ref": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.ref),
            "frontier": value.frontier.toString(),
            "digest": value.digest,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationSourcePin {
        if (this !== CurationSourcePin_JsonCodec .lazyInstance.value) {
            return CurationSourcePin_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationSourcePin (
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["ref"]),
            BaboonJsonDecode.i64(obj["frontier"]),
            obj["digest"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationSourcePin_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationSourcePin_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationSourcePin'
    public baboonTypeIdentifier() {
        return CurationSourcePin_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationSourcePin_JsonCodec())
    public static get instance(): CurationSourcePin_JsonCodec {
        return CurationSourcePin_JsonCodec.lazyInstance.value
    }
}

export class CurationSourcePin_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationSourcePin, writer: BaboonBinWriter): void {
        if (this !== CurationSourcePin_UEBACodec.lazyInstance.value) {
            CurationSourcePin_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI64(buffer, value.frontier);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.digest);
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
            BinTools.writeI64(writer, value.frontier);
            BinTools.writeString(writer, value.digest);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationSourcePin {
        if (this !== CurationSourcePin_UEBACodec .lazyInstance.value) {
            return CurationSourcePin_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ref = Ref_UEBACodec.instance.decode(ctx, reader);
        const frontier = BinTools.readI64(reader);
        const digest = BinTools.readString(reader);
        return new CurationSourcePin(
            ref,
            frontier,
            digest,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationSourcePin_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationSourcePin_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationSourcePin'
    public baboonTypeIdentifier() {
        return CurationSourcePin_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationSourcePin_UEBACodec())
    public static get instance(): CurationSourcePin_UEBACodec {
        return CurationSourcePin_UEBACodec.lazyInstance.value
    }
}