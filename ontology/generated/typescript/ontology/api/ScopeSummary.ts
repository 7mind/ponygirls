import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CurationAttemptSummary, CurationAttemptSummary_JsonCodec, CurationAttemptSummary_UEBACodec} from './CurationAttemptSummary.js'
import {CurationState, CurationState_JsonCodec, CurationState_UEBACodec} from './CurationState.js'

export class ScopeSummary implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _generation: bigint;
    private readonly _frontier: bigint;
    private readonly _coveredFrontier: bigint;
    private readonly _curation: CurationState;
    private readonly _failure: string | undefined;
    private readonly _rdfGeneration: bigint | undefined;
    private readonly _lastPublicationGeneration: bigint | undefined;
    private readonly _attempt: CurationAttemptSummary | undefined;

    constructor(scope: string, generation: bigint, frontier: bigint, coveredFrontier: bigint, curation: CurationState, failure: string | undefined, rdfGeneration: bigint | undefined, lastPublicationGeneration: bigint | undefined, attempt: CurationAttemptSummary | undefined) {
        this._scope = scope
        this._generation = generation
        this._frontier = frontier
        this._coveredFrontier = coveredFrontier
        this._curation = curation
        this._failure = failure
        this._rdfGeneration = rdfGeneration
        this._lastPublicationGeneration = lastPublicationGeneration
        this._attempt = attempt
    }

    public get scope(): string {
        return this._scope;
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
    public get curation(): CurationState {
        return this._curation;
    }
    public get failure(): string | undefined {
        return this._failure;
    }
    public get rdfGeneration(): bigint | undefined {
        return this._rdfGeneration;
    }
    public get lastPublicationGeneration(): bigint | undefined {
        return this._lastPublicationGeneration;
    }
    public get attempt(): CurationAttemptSummary | undefined {
        return this._attempt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            generation: this._generation,
            frontier: this._frontier,
            coveredFrontier: this._coveredFrontier,
            curation: this._curation,
            failure: this._failure !== undefined ? this._failure : undefined,
            rdfGeneration: this._rdfGeneration !== undefined ? this._rdfGeneration : undefined,
            lastPublicationGeneration: this._lastPublicationGeneration !== undefined ? this._lastPublicationGeneration : undefined,
            attempt: this._attempt !== undefined ? this._attempt : undefined
        };
    }

    public with(overrides: {scope?: string; generation?: bigint; frontier?: bigint; coveredFrontier?: bigint; curation?: CurationState; failure?: string | undefined; rdfGeneration?: bigint | undefined; lastPublicationGeneration?: bigint | undefined; attempt?: CurationAttemptSummary | undefined}): ScopeSummary {
        return new ScopeSummary(
            'scope' in overrides ? overrides.scope! : this._scope,
            'generation' in overrides ? overrides.generation! : this._generation,
            'frontier' in overrides ? overrides.frontier! : this._frontier,
            'coveredFrontier' in overrides ? overrides.coveredFrontier! : this._coveredFrontier,
            'curation' in overrides ? overrides.curation! : this._curation,
            'failure' in overrides ? overrides.failure! : this._failure,
            'rdfGeneration' in overrides ? overrides.rdfGeneration! : this._rdfGeneration,
            'lastPublicationGeneration' in overrides ? overrides.lastPublicationGeneration! : this._lastPublicationGeneration,
            'attempt' in overrides ? overrides.attempt! : this._attempt
        );
    }

    public static fromPlain(obj: {scope: string; generation: bigint; frontier: bigint; coveredFrontier: bigint; curation: CurationState; failure: string | undefined; rdfGeneration: bigint | undefined; lastPublicationGeneration: bigint | undefined; attempt: CurationAttemptSummary | undefined}): ScopeSummary {
        return new ScopeSummary(
            obj.scope,
            obj.generation,
            obj.frontier,
            obj.coveredFrontier,
            obj.curation,
            obj.failure,
            obj.rdfGeneration,
            obj.lastPublicationGeneration,
            obj.attempt
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ScopeSummary.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ScopeSummary.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ScopeSummary'
    public baboonTypeIdentifier() {
        return ScopeSummary.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ScopeSummary.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ScopeSummary.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ScopeSummary.BaboonMinReaderVersions
    }
    public static jsonCodec(): ScopeSummary_JsonCodec {
        return ScopeSummary_JsonCodec.instance
    }
    public static binCodec(): ScopeSummary_UEBACodec {
        return ScopeSummary_UEBACodec.instance
    }
}

export class ScopeSummary_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ScopeSummary): unknown {
        if (this !== ScopeSummary_JsonCodec.lazyInstance.value) {
          return ScopeSummary_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "generation": value.generation.toString(),
            "frontier": value.frontier.toString(),
            "coveredFrontier": value.coveredFrontier.toString(),
            "curation": CurationState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.curation),
            "failure": value.failure === undefined ? null : value.failure,
            "rdfGeneration": value.rdfGeneration === undefined ? null : value.rdfGeneration.toString(),
            "lastPublicationGeneration": value.lastPublicationGeneration === undefined ? null : value.lastPublicationGeneration.toString(),
            "attempt": value.attempt === undefined ? null : CurationAttemptSummary_JsonCodec.instance.encode(BaboonCodecContext.Default, value.attempt),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ScopeSummary {
        if (this !== ScopeSummary_JsonCodec .lazyInstance.value) {
            return ScopeSummary_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ScopeSummary (
            obj["scope"] as string,
            BaboonJsonDecode.i64(obj["generation"]),
            BaboonJsonDecode.i64(obj["frontier"]),
            BaboonJsonDecode.i64(obj["coveredFrontier"]),
            CurationState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["curation"]),
            obj["failure"] === undefined || obj["failure"] === null ? undefined : obj["failure"] === undefined || obj["failure"] === null ? undefined : obj["failure"] as string,
            obj["rdfGeneration"] === undefined || obj["rdfGeneration"] === null ? undefined : obj["rdfGeneration"] === undefined || obj["rdfGeneration"] === null ? undefined : BaboonJsonDecode.i64(obj["rdfGeneration"]),
            obj["lastPublicationGeneration"] === undefined || obj["lastPublicationGeneration"] === null ? undefined : obj["lastPublicationGeneration"] === undefined || obj["lastPublicationGeneration"] === null ? undefined : BaboonJsonDecode.i64(obj["lastPublicationGeneration"]),
            obj["attempt"] === undefined || obj["attempt"] === null ? undefined : obj["attempt"] === undefined || obj["attempt"] === null ? undefined : CurationAttemptSummary_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["attempt"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ScopeSummary_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ScopeSummary_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ScopeSummary'
    public baboonTypeIdentifier() {
        return ScopeSummary_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ScopeSummary_JsonCodec())
    public static get instance(): ScopeSummary_JsonCodec {
        return ScopeSummary_JsonCodec.lazyInstance.value
    }
}

export class ScopeSummary_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ScopeSummary, writer: BaboonBinWriter): void {
        if (this !== ScopeSummary_UEBACodec.lazyInstance.value) {
            ScopeSummary_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
                
                CurationState_UEBACodec.instance.encode(ctx, value.curation, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.failure === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.failure);
            }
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
                if (value.rdfGeneration === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.rdfGeneration);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.lastPublicationGeneration === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.lastPublicationGeneration);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.attempt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                CurationAttemptSummary_UEBACodec.instance.encode(ctx, value.attempt, buffer);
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
            BinTools.writeString(writer, value.scope);
            BinTools.writeI64(writer, value.generation);
            BinTools.writeI64(writer, value.frontier);
            BinTools.writeI64(writer, value.coveredFrontier);
            CurationState_UEBACodec.instance.encode(ctx, value.curation, writer);
            if (value.failure === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.failure);
            }
            if (value.rdfGeneration === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.rdfGeneration);
            }
            if (value.lastPublicationGeneration === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.lastPublicationGeneration);
            }
            if (value.attempt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                CurationAttemptSummary_UEBACodec.instance.encode(ctx, value.attempt, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ScopeSummary {
        if (this !== ScopeSummary_UEBACodec .lazyInstance.value) {
            return ScopeSummary_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const generation = BinTools.readI64(reader);
        const frontier = BinTools.readI64(reader);
        const coveredFrontier = BinTools.readI64(reader);
        const curation = CurationState_UEBACodec.instance.decode(ctx, reader);
        const failure = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const rdfGeneration = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const lastPublicationGeneration = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const attempt = (!BinTools.readBool(reader) ? undefined : CurationAttemptSummary_UEBACodec.instance.decode(ctx, reader));
        return new ScopeSummary(
            scope,
            generation,
            frontier,
            coveredFrontier,
            curation,
            failure,
            rdfGeneration,
            lastPublicationGeneration,
            attempt,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ScopeSummary_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ScopeSummary_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ScopeSummary'
    public baboonTypeIdentifier() {
        return ScopeSummary_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ScopeSummary_UEBACodec())
    public static get instance(): ScopeSummary_UEBACodec {
        return ScopeSummary_UEBACodec.lazyInstance.value
    }
}