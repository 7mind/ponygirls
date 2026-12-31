import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class CurationPublicationReceipt implements BaboonGeneratedLatest {
    private readonly _attemptId: string;
    private readonly _scope: string;
    private readonly _input: Ref;
    private readonly _generation: bigint;
    private readonly _frontier: bigint;
    private readonly _coveredFrontier: bigint;
    private readonly _recordedAt: string;

    constructor(attemptId: string, scope: string, input: Ref, generation: bigint, frontier: bigint, coveredFrontier: bigint, recordedAt: string) {
        this._attemptId = attemptId
        this._scope = scope
        this._input = input
        this._generation = generation
        this._frontier = frontier
        this._coveredFrontier = coveredFrontier
        this._recordedAt = recordedAt
    }

    public get attemptId(): string {
        return this._attemptId;
    }
    public get scope(): string {
        return this._scope;
    }
    public get input(): Ref {
        return this._input;
    }
    public get generation(): bigint {
        return this._generation;
    }
    public get frontier(): bigint {
        return this._frontier;
    }
    public get coveredFrontier(): bigint {
        return this._coveredFrontier;
    }
    public get recordedAt(): string {
        return this._recordedAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            attemptId: this._attemptId,
            scope: this._scope,
            input: this._input,
            generation: this._generation,
            frontier: this._frontier,
            coveredFrontier: this._coveredFrontier,
            recordedAt: this._recordedAt
        };
    }

    public with(overrides: {attemptId?: string; scope?: string; input?: Ref; generation?: bigint; frontier?: bigint; coveredFrontier?: bigint; recordedAt?: string}): CurationPublicationReceipt {
        return new CurationPublicationReceipt(
            'attemptId' in overrides ? overrides.attemptId! : this._attemptId,
            'scope' in overrides ? overrides.scope! : this._scope,
            'input' in overrides ? overrides.input! : this._input,
            'generation' in overrides ? overrides.generation! : this._generation,
            'frontier' in overrides ? overrides.frontier! : this._frontier,
            'coveredFrontier' in overrides ? overrides.coveredFrontier! : this._coveredFrontier,
            'recordedAt' in overrides ? overrides.recordedAt! : this._recordedAt
        );
    }

    public static fromPlain(obj: {attemptId: string; scope: string; input: Ref; generation: bigint; frontier: bigint; coveredFrontier: bigint; recordedAt: string}): CurationPublicationReceipt {
        return new CurationPublicationReceipt(
            obj.attemptId,
            obj.scope,
            obj.input,
            obj.generation,
            obj.frontier,
            obj.coveredFrontier,
            obj.recordedAt
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationPublicationReceipt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationPublicationReceipt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationPublicationReceipt'
    public baboonTypeIdentifier() {
        return CurationPublicationReceipt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationPublicationReceipt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationPublicationReceipt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationPublicationReceipt.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationPublicationReceipt_JsonCodec {
        return CurationPublicationReceipt_JsonCodec.instance
    }
    public static binCodec(): CurationPublicationReceipt_UEBACodec {
        return CurationPublicationReceipt_UEBACodec.instance
    }
}

export class CurationPublicationReceipt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationPublicationReceipt): unknown {
        if (this !== CurationPublicationReceipt_JsonCodec.lazyInstance.value) {
          return CurationPublicationReceipt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "attemptId": value.attemptId,
            "scope": value.scope,
            "input": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.input),
            "generation": value.generation.toString(),
            "frontier": value.frontier.toString(),
            "coveredFrontier": value.coveredFrontier.toString(),
            "recordedAt": value.recordedAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationPublicationReceipt {
        if (this !== CurationPublicationReceipt_JsonCodec .lazyInstance.value) {
            return CurationPublicationReceipt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationPublicationReceipt (
            obj["attemptId"] as string,
            obj["scope"] as string,
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["input"]),
            BaboonJsonDecode.i64(obj["generation"]),
            BaboonJsonDecode.i64(obj["frontier"]),
            BaboonJsonDecode.i64(obj["coveredFrontier"]),
            obj["recordedAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationPublicationReceipt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationPublicationReceipt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationPublicationReceipt'
    public baboonTypeIdentifier() {
        return CurationPublicationReceipt_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationPublicationReceipt_JsonCodec())
    public static get instance(): CurationPublicationReceipt_JsonCodec {
        return CurationPublicationReceipt_JsonCodec.lazyInstance.value
    }
}

export class CurationPublicationReceipt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationPublicationReceipt, writer: BaboonBinWriter): void {
        if (this !== CurationPublicationReceipt_UEBACodec.lazyInstance.value) {
            CurationPublicationReceipt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.attemptId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.input, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.generation);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
                
                BinTools.writeI64(buffer, value.coveredFrontier);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.recordedAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.attemptId);
            BinTools.writeString(writer, value.scope);
            Ref_UEBACodec.instance.encode(ctx, value.input, writer);
            BinTools.writeI64(writer, value.generation);
            BinTools.writeI64(writer, value.frontier);
            BinTools.writeI64(writer, value.coveredFrontier);
            BinTools.writeString(writer, value.recordedAt);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationPublicationReceipt {
        if (this !== CurationPublicationReceipt_UEBACodec .lazyInstance.value) {
            return CurationPublicationReceipt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const attemptId = BinTools.readUuid(reader);
        const scope = BinTools.readString(reader);
        const input = Ref_UEBACodec.instance.decode(ctx, reader);
        const generation = BinTools.readI64(reader);
        const frontier = BinTools.readI64(reader);
        const coveredFrontier = BinTools.readI64(reader);
        const recordedAt = BinTools.readString(reader);
        return new CurationPublicationReceipt(
            attemptId,
            scope,
            input,
            generation,
            frontier,
            coveredFrontier,
            recordedAt,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationPublicationReceipt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationPublicationReceipt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationPublicationReceipt'
    public baboonTypeIdentifier() {
        return CurationPublicationReceipt_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationPublicationReceipt_UEBACodec())
    public static get instance(): CurationPublicationReceipt_UEBACodec {
        return CurationPublicationReceipt_UEBACodec.lazyInstance.value
    }
}