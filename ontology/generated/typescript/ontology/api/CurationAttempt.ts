import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CurationAttemptState, CurationAttemptState_JsonCodec, CurationAttemptState_UEBACodec} from './CurationAttemptState.js'
import {CurationCandidate, CurationCandidate_JsonCodec, CurationCandidate_UEBACodec} from './CurationCandidate.js'
import {CurationClaim, CurationClaim_JsonCodec, CurationClaim_UEBACodec} from './CurationClaim.js'
import {CurationInputManifest, CurationInputManifest_JsonCodec, CurationInputManifest_UEBACodec} from './CurationInputManifest.js'
import {CurationPublicationReceipt, CurationPublicationReceipt_JsonCodec, CurationPublicationReceipt_UEBACodec} from './CurationPublicationReceipt.js'

export class CurationAttempt implements BaboonGeneratedLatest {
    private readonly _claim: CurationClaim;
    private readonly _state: CurationAttemptState;
    private readonly _inputManifest: CurationInputManifest | undefined;
    private readonly _candidate: CurationCandidate | undefined;
    private readonly _publication: CurationPublicationReceipt | undefined;
    private readonly _terminalCode: string | undefined;
    private readonly _auditUncertain: boolean;
    private readonly _finishedAt: string | undefined;

    constructor(claim: CurationClaim, state: CurationAttemptState, inputManifest: CurationInputManifest | undefined, candidate: CurationCandidate | undefined, publication: CurationPublicationReceipt | undefined, terminalCode: string | undefined, auditUncertain: boolean, finishedAt: string | undefined) {
        this._claim = claim
        this._state = state
        this._inputManifest = inputManifest
        this._candidate = candidate
        this._publication = publication
        this._terminalCode = terminalCode
        this._auditUncertain = auditUncertain
        this._finishedAt = finishedAt
    }

    public get claim(): CurationClaim {
        return this._claim;
    }
    public get state(): CurationAttemptState {
        return this._state;
    }
    public get inputManifest(): CurationInputManifest | undefined {
        return this._inputManifest;
    }
    public get candidate(): CurationCandidate | undefined {
        return this._candidate;
    }
    public get publication(): CurationPublicationReceipt | undefined {
        return this._publication;
    }
    public get terminalCode(): string | undefined {
        return this._terminalCode;
    }
    public get auditUncertain(): boolean {
        return this._auditUncertain;
    }
    public get finishedAt(): string | undefined {
        return this._finishedAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            claim: this._claim,
            state: this._state,
            inputManifest: this._inputManifest !== undefined ? this._inputManifest : undefined,
            candidate: this._candidate !== undefined ? this._candidate : undefined,
            publication: this._publication !== undefined ? this._publication : undefined,
            terminalCode: this._terminalCode !== undefined ? this._terminalCode : undefined,
            auditUncertain: this._auditUncertain,
            finishedAt: this._finishedAt !== undefined ? this._finishedAt : undefined
        };
    }

    public with(overrides: {claim?: CurationClaim; state?: CurationAttemptState; inputManifest?: CurationInputManifest | undefined; candidate?: CurationCandidate | undefined; publication?: CurationPublicationReceipt | undefined; terminalCode?: string | undefined; auditUncertain?: boolean; finishedAt?: string | undefined}): CurationAttempt {
        return new CurationAttempt(
            'claim' in overrides ? overrides.claim! : this._claim,
            'state' in overrides ? overrides.state! : this._state,
            'inputManifest' in overrides ? overrides.inputManifest! : this._inputManifest,
            'candidate' in overrides ? overrides.candidate! : this._candidate,
            'publication' in overrides ? overrides.publication! : this._publication,
            'terminalCode' in overrides ? overrides.terminalCode! : this._terminalCode,
            'auditUncertain' in overrides ? overrides.auditUncertain! : this._auditUncertain,
            'finishedAt' in overrides ? overrides.finishedAt! : this._finishedAt
        );
    }

    public static fromPlain(obj: {claim: CurationClaim; state: CurationAttemptState; inputManifest: CurationInputManifest | undefined; candidate: CurationCandidate | undefined; publication: CurationPublicationReceipt | undefined; terminalCode: string | undefined; auditUncertain: boolean; finishedAt: string | undefined}): CurationAttempt {
        return new CurationAttempt(
            obj.claim,
            obj.state,
            obj.inputManifest,
            obj.candidate,
            obj.publication,
            obj.terminalCode,
            obj.auditUncertain,
            obj.finishedAt
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAttempt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAttempt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAttempt'
    public baboonTypeIdentifier() {
        return CurationAttempt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationAttempt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationAttempt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationAttempt.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationAttempt_JsonCodec {
        return CurationAttempt_JsonCodec.instance
    }
    public static binCodec(): CurationAttempt_UEBACodec {
        return CurationAttempt_UEBACodec.instance
    }
}

export class CurationAttempt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationAttempt): unknown {
        if (this !== CurationAttempt_JsonCodec.lazyInstance.value) {
          return CurationAttempt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "claim": CurationClaim_JsonCodec.instance.encode(BaboonCodecContext.Default, value.claim),
            "state": CurationAttemptState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "inputManifest": value.inputManifest === undefined ? null : CurationInputManifest_JsonCodec.instance.encode(BaboonCodecContext.Default, value.inputManifest),
            "candidate": value.candidate === undefined ? null : CurationCandidate_JsonCodec.instance.encode(BaboonCodecContext.Default, value.candidate),
            "publication": value.publication === undefined ? null : CurationPublicationReceipt_JsonCodec.instance.encode(BaboonCodecContext.Default, value.publication),
            "terminalCode": value.terminalCode === undefined ? null : value.terminalCode,
            "auditUncertain": value.auditUncertain,
            "finishedAt": value.finishedAt === undefined ? null : value.finishedAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationAttempt {
        if (this !== CurationAttempt_JsonCodec .lazyInstance.value) {
            return CurationAttempt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationAttempt (
            CurationClaim_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["claim"]),
            CurationAttemptState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]),
            obj["inputManifest"] === undefined || obj["inputManifest"] === null ? undefined : obj["inputManifest"] === undefined || obj["inputManifest"] === null ? undefined : CurationInputManifest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["inputManifest"]),
            obj["candidate"] === undefined || obj["candidate"] === null ? undefined : obj["candidate"] === undefined || obj["candidate"] === null ? undefined : CurationCandidate_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["candidate"]),
            obj["publication"] === undefined || obj["publication"] === null ? undefined : obj["publication"] === undefined || obj["publication"] === null ? undefined : CurationPublicationReceipt_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["publication"]),
            obj["terminalCode"] === undefined || obj["terminalCode"] === null ? undefined : obj["terminalCode"] === undefined || obj["terminalCode"] === null ? undefined : obj["terminalCode"] as string,
            obj["auditUncertain"] as boolean,
            obj["finishedAt"] === undefined || obj["finishedAt"] === null ? undefined : obj["finishedAt"] === undefined || obj["finishedAt"] === null ? undefined : obj["finishedAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAttempt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAttempt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAttempt'
    public baboonTypeIdentifier() {
        return CurationAttempt_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAttempt_JsonCodec())
    public static get instance(): CurationAttempt_JsonCodec {
        return CurationAttempt_JsonCodec.lazyInstance.value
    }
}

export class CurationAttempt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationAttempt, writer: BaboonBinWriter): void {
        if (this !== CurationAttempt_UEBACodec.lazyInstance.value) {
            CurationAttempt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                CurationClaim_UEBACodec.instance.encode(ctx, value.claim, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                CurationAttemptState_UEBACodec.instance.encode(ctx, value.state, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.inputManifest === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                CurationInputManifest_UEBACodec.instance.encode(ctx, value.inputManifest, buffer);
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
                if (value.candidate === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                CurationCandidate_UEBACodec.instance.encode(ctx, value.candidate, buffer);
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
                if (value.publication === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                CurationPublicationReceipt_UEBACodec.instance.encode(ctx, value.publication, buffer);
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
                if (value.terminalCode === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.terminalCode);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.auditUncertain);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.finishedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.finishedAt);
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
            CurationClaim_UEBACodec.instance.encode(ctx, value.claim, writer);
            CurationAttemptState_UEBACodec.instance.encode(ctx, value.state, writer);
            if (value.inputManifest === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                CurationInputManifest_UEBACodec.instance.encode(ctx, value.inputManifest, writer);
            }
            if (value.candidate === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                CurationCandidate_UEBACodec.instance.encode(ctx, value.candidate, writer);
            }
            if (value.publication === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                CurationPublicationReceipt_UEBACodec.instance.encode(ctx, value.publication, writer);
            }
            if (value.terminalCode === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.terminalCode);
            }
            BinTools.writeBool(writer, value.auditUncertain);
            if (value.finishedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.finishedAt);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationAttempt {
        if (this !== CurationAttempt_UEBACodec .lazyInstance.value) {
            return CurationAttempt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const claim = CurationClaim_UEBACodec.instance.decode(ctx, reader);
        const state = CurationAttemptState_UEBACodec.instance.decode(ctx, reader);
        const inputManifest = (!BinTools.readBool(reader) ? undefined : CurationInputManifest_UEBACodec.instance.decode(ctx, reader));
        const candidate = (!BinTools.readBool(reader) ? undefined : CurationCandidate_UEBACodec.instance.decode(ctx, reader));
        const publication = (!BinTools.readBool(reader) ? undefined : CurationPublicationReceipt_UEBACodec.instance.decode(ctx, reader));
        const terminalCode = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const auditUncertain = BinTools.readBool(reader);
        const finishedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new CurationAttempt(
            claim,
            state,
            inputManifest,
            candidate,
            publication,
            terminalCode,
            auditUncertain,
            finishedAt,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAttempt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAttempt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAttempt'
    public baboonTypeIdentifier() {
        return CurationAttempt_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAttempt_UEBACodec())
    public static get instance(): CurationAttempt_UEBACodec {
        return CurationAttempt_UEBACodec.lazyInstance.value
    }
}