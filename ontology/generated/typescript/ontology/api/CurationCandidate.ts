import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CurationProposal, CurationProposal_JsonCodec, CurationProposal_UEBACodec} from './CurationProposal.js'

export class CurationCandidate implements BaboonGeneratedLatest {
    private readonly _attemptId: string;
    private readonly _inputDigest: string;
    private readonly _responseOrdinal: number;
    private readonly _responseDigest: string;
    private readonly _proposal: CurationProposal;
    private readonly _proposalDigest: string;

    constructor(attemptId: string, inputDigest: string, responseOrdinal: number, responseDigest: string, proposal: CurationProposal, proposalDigest: string) {
        this._attemptId = attemptId
        this._inputDigest = inputDigest
        this._responseOrdinal = responseOrdinal
        this._responseDigest = responseDigest
        this._proposal = proposal
        this._proposalDigest = proposalDigest
    }

    public get attemptId(): string {
        return this._attemptId;
    }
    public get inputDigest(): string {
        return this._inputDigest;
    }
    public get responseOrdinal(): number {
        return this._responseOrdinal;
    }
    public get responseDigest(): string {
        return this._responseDigest;
    }
    public get proposal(): CurationProposal {
        return this._proposal;
    }
    public get proposalDigest(): string {
        return this._proposalDigest;
    }

    public toJSON(): Record<string, unknown> {
        return {
            attemptId: this._attemptId,
            inputDigest: this._inputDigest,
            responseOrdinal: this._responseOrdinal,
            responseDigest: this._responseDigest,
            proposal: this._proposal,
            proposalDigest: this._proposalDigest
        };
    }

    public with(overrides: {attemptId?: string; inputDigest?: string; responseOrdinal?: number; responseDigest?: string; proposal?: CurationProposal; proposalDigest?: string}): CurationCandidate {
        return new CurationCandidate(
            'attemptId' in overrides ? overrides.attemptId! : this._attemptId,
            'inputDigest' in overrides ? overrides.inputDigest! : this._inputDigest,
            'responseOrdinal' in overrides ? overrides.responseOrdinal! : this._responseOrdinal,
            'responseDigest' in overrides ? overrides.responseDigest! : this._responseDigest,
            'proposal' in overrides ? overrides.proposal! : this._proposal,
            'proposalDigest' in overrides ? overrides.proposalDigest! : this._proposalDigest
        );
    }

    public static fromPlain(obj: {attemptId: string; inputDigest: string; responseOrdinal: number; responseDigest: string; proposal: CurationProposal; proposalDigest: string}): CurationCandidate {
        return new CurationCandidate(
            obj.attemptId,
            obj.inputDigest,
            obj.responseOrdinal,
            obj.responseDigest,
            obj.proposal,
            obj.proposalDigest
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationCandidate.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationCandidate.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationCandidate'
    public baboonTypeIdentifier() {
        return CurationCandidate.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationCandidate.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationCandidate.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationCandidate.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationCandidate_JsonCodec {
        return CurationCandidate_JsonCodec.instance
    }
    public static binCodec(): CurationCandidate_UEBACodec {
        return CurationCandidate_UEBACodec.instance
    }
}

export class CurationCandidate_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationCandidate): unknown {
        if (this !== CurationCandidate_JsonCodec.lazyInstance.value) {
          return CurationCandidate_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "attemptId": value.attemptId,
            "inputDigest": value.inputDigest,
            "responseOrdinal": value.responseOrdinal,
            "responseDigest": value.responseDigest,
            "proposal": CurationProposal_JsonCodec.instance.encode(BaboonCodecContext.Default, value.proposal),
            "proposalDigest": value.proposalDigest,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationCandidate {
        if (this !== CurationCandidate_JsonCodec .lazyInstance.value) {
            return CurationCandidate_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationCandidate (
            obj["attemptId"] as string,
            obj["inputDigest"] as string,
            BaboonJsonDecode.i32(obj["responseOrdinal"]),
            obj["responseDigest"] as string,
            CurationProposal_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["proposal"]),
            obj["proposalDigest"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationCandidate_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationCandidate_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationCandidate'
    public baboonTypeIdentifier() {
        return CurationCandidate_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationCandidate_JsonCodec())
    public static get instance(): CurationCandidate_JsonCodec {
        return CurationCandidate_JsonCodec.lazyInstance.value
    }
}

export class CurationCandidate_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationCandidate, writer: BaboonBinWriter): void {
        if (this !== CurationCandidate_UEBACodec.lazyInstance.value) {
            CurationCandidate_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.inputDigest);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.responseOrdinal);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.responseDigest);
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
                CurationProposal_UEBACodec.instance.encode(ctx, value.proposal, buffer);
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
                BinTools.writeString(buffer, value.proposalDigest);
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
            BinTools.writeString(writer, value.inputDigest);
            BinTools.writeI32(writer, value.responseOrdinal);
            BinTools.writeString(writer, value.responseDigest);
            CurationProposal_UEBACodec.instance.encode(ctx, value.proposal, writer);
            BinTools.writeString(writer, value.proposalDigest);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationCandidate {
        if (this !== CurationCandidate_UEBACodec .lazyInstance.value) {
            return CurationCandidate_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const attemptId = BinTools.readUuid(reader);
        const inputDigest = BinTools.readString(reader);
        const responseOrdinal = BinTools.readI32(reader);
        const responseDigest = BinTools.readString(reader);
        const proposal = CurationProposal_UEBACodec.instance.decode(ctx, reader);
        const proposalDigest = BinTools.readString(reader);
        return new CurationCandidate(
            attemptId,
            inputDigest,
            responseOrdinal,
            responseDigest,
            proposal,
            proposalDigest,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationCandidate_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationCandidate_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationCandidate'
    public baboonTypeIdentifier() {
        return CurationCandidate_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationCandidate_UEBACodec())
    public static get instance(): CurationCandidate_UEBACodec {
        return CurationCandidate_UEBACodec.lazyInstance.value
    }
}