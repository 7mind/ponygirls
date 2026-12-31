import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Artifact, Artifact_JsonCodec, Artifact_UEBACodec} from './Artifact.js'
import {SearchEvidence, SearchEvidence_JsonCodec, SearchEvidence_UEBACodec} from './SearchEvidence.js'

export class SearchHit implements BaboonGeneratedLatest {
    private readonly _artifact: Artifact;
    private readonly _sourceVersion: string;
    private readonly _generationId: string;
    private readonly _policyId: string;
    private readonly _embeddingProfile: string | undefined;
    private readonly _embeddingSpace: string | undefined;
    private readonly _evidence: Array<SearchEvidence>;
    private readonly _score: number;

    constructor(artifact: Artifact, sourceVersion: string, generationId: string, policyId: string, embeddingProfile: string | undefined, embeddingSpace: string | undefined, evidence: Array<SearchEvidence>, score: number) {
        this._artifact = artifact
        this._sourceVersion = sourceVersion
        this._generationId = generationId
        this._policyId = policyId
        this._embeddingProfile = embeddingProfile
        this._embeddingSpace = embeddingSpace
        this._evidence = evidence
        this._score = score
    }

    public get artifact(): Artifact {
        return this._artifact;
    }
    public get sourceVersion(): string {
        return this._sourceVersion;
    }
    public get generationId(): string {
        return this._generationId;
    }
    public get policyId(): string {
        return this._policyId;
    }
    public get embeddingProfile(): string | undefined {
        return this._embeddingProfile;
    }
    public get embeddingSpace(): string | undefined {
        return this._embeddingSpace;
    }
    public get evidence(): Array<SearchEvidence> {
        return this._evidence;
    }
    public get score(): number {
        return this._score;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifact: this._artifact,
            sourceVersion: this._sourceVersion,
            generationId: this._generationId,
            policyId: this._policyId,
            embeddingProfile: this._embeddingProfile !== undefined ? this._embeddingProfile : undefined,
            embeddingSpace: this._embeddingSpace !== undefined ? this._embeddingSpace : undefined,
            evidence: this._evidence,
            score: this._score
        };
    }

    public with(overrides: {artifact?: Artifact; sourceVersion?: string; generationId?: string; policyId?: string; embeddingProfile?: string | undefined; embeddingSpace?: string | undefined; evidence?: Array<SearchEvidence>; score?: number}): SearchHit {
        return new SearchHit(
            'artifact' in overrides ? overrides.artifact! : this._artifact,
            'sourceVersion' in overrides ? overrides.sourceVersion! : this._sourceVersion,
            'generationId' in overrides ? overrides.generationId! : this._generationId,
            'policyId' in overrides ? overrides.policyId! : this._policyId,
            'embeddingProfile' in overrides ? overrides.embeddingProfile! : this._embeddingProfile,
            'embeddingSpace' in overrides ? overrides.embeddingSpace! : this._embeddingSpace,
            'evidence' in overrides ? overrides.evidence! : this._evidence,
            'score' in overrides ? overrides.score! : this._score
        );
    }

    public static fromPlain(obj: {artifact: Artifact; sourceVersion: string; generationId: string; policyId: string; embeddingProfile: string | undefined; embeddingSpace: string | undefined; evidence: Array<SearchEvidence>; score: number}): SearchHit {
        return new SearchHit(
            obj.artifact,
            obj.sourceVersion,
            obj.generationId,
            obj.policyId,
            obj.embeddingProfile,
            obj.embeddingSpace,
            obj.evidence,
            obj.score
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchHit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchHit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SearchHit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SearchHit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SearchHit.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchHit_JsonCodec {
        return SearchHit_JsonCodec.instance
    }
    public static binCodec(): SearchHit_UEBACodec {
        return SearchHit_UEBACodec.instance
    }
}

export class SearchHit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchHit): unknown {
        if (this !== SearchHit_JsonCodec.lazyInstance.value) {
          return SearchHit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifact": Artifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value.artifact),
            "sourceVersion": value.sourceVersion,
            "generationId": value.generationId,
            "policyId": value.policyId,
            "embeddingProfile": value.embeddingProfile === undefined ? null : value.embeddingProfile,
            "embeddingSpace": value.embeddingSpace === undefined ? null : value.embeddingSpace,
            "evidence": Array.from(value.evidence).map(item => SearchEvidence_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "score": value.score,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchHit {
        if (this !== SearchHit_JsonCodec .lazyInstance.value) {
            return SearchHit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchHit (
            Artifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["artifact"]),
            obj["sourceVersion"] as string,
            obj["generationId"] as string,
            obj["policyId"] as string,
            obj["embeddingProfile"] === undefined || obj["embeddingProfile"] === null ? undefined : obj["embeddingProfile"] === undefined || obj["embeddingProfile"] === null ? undefined : obj["embeddingProfile"] as string,
            obj["embeddingSpace"] === undefined || obj["embeddingSpace"] === null ? undefined : obj["embeddingSpace"] === undefined || obj["embeddingSpace"] === null ? undefined : obj["embeddingSpace"] as string,
            (obj["evidence"] as unknown[]).map(item => SearchEvidence_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["score"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchHit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchHit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchHit_JsonCodec())
    public static get instance(): SearchHit_JsonCodec {
        return SearchHit_JsonCodec.lazyInstance.value
    }
}

export class SearchHit_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchHit, writer: BaboonBinWriter): void {
        if (this !== SearchHit_UEBACodec.lazyInstance.value) {
            SearchHit_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Artifact_UEBACodec.instance.encode(ctx, value.artifact, buffer);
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
                BinTools.writeString(buffer, value.sourceVersion);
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
                BinTools.writeString(buffer, value.generationId);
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
                BinTools.writeString(buffer, value.policyId);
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
                if (value.embeddingProfile === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.embeddingProfile);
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
                if (value.embeddingSpace === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.embeddingSpace);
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
                BinTools.writeI32(buffer, Array.from(value.evidence).length);
            for (const item of value.evidence) {
                SearchEvidence_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.score);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Artifact_UEBACodec.instance.encode(ctx, value.artifact, writer);
            BinTools.writeString(writer, value.sourceVersion);
            BinTools.writeString(writer, value.generationId);
            BinTools.writeString(writer, value.policyId);
            if (value.embeddingProfile === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.embeddingProfile);
            }
            if (value.embeddingSpace === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.embeddingSpace);
            }
            BinTools.writeI32(writer, Array.from(value.evidence).length);
            for (const item of value.evidence) {
                SearchEvidence_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeF64(writer, value.score);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchHit {
        if (this !== SearchHit_UEBACodec .lazyInstance.value) {
            return SearchHit_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifact = Artifact_UEBACodec.instance.decode(ctx, reader);
        const sourceVersion = BinTools.readString(reader);
        const generationId = BinTools.readString(reader);
        const policyId = BinTools.readString(reader);
        const embeddingProfile = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const embeddingSpace = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const evidence = Array.from({ length: BinTools.readCount(reader) }, () => SearchEvidence_UEBACodec.instance.decode(ctx, reader));
        const score = BinTools.readF64(reader);
        return new SearchHit(
            artifact,
            sourceVersion,
            generationId,
            policyId,
            embeddingProfile,
            embeddingSpace,
            evidence,
            score,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchHit_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchHit_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchHit_UEBACodec())
    public static get instance(): SearchHit_UEBACodec {
        return SearchHit_UEBACodec.lazyInstance.value
    }
}