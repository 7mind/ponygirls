import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CurationAttemptState, CurationAttemptState_JsonCodec, CurationAttemptState_UEBACodec} from './CurationAttemptState.js'
import {CurationAuditStage, CurationAuditStage_JsonCodec, CurationAuditStage_UEBACodec} from './CurationAuditStage.js'

export class CurationAttemptSummary implements BaboonGeneratedLatest {
    private readonly _attemptId: string;
    private readonly _baseGeneration: bigint;
    private readonly _frontier: bigint;
    private readonly _previousCoveredFrontier: bigint;
    private readonly _state: CurationAttemptState;
    private readonly _inputDigest: string | undefined;
    private readonly _lastOrdinal: number | undefined;
    private readonly _lastStage: CurationAuditStage | undefined;
    private readonly _terminalCode: string | undefined;
    private readonly _auditUncertain: boolean;
    private readonly _claimedAt: string;
    private readonly _deadlineAt: string;
    private readonly _finishedAt: string | undefined;

    constructor(attemptId: string, baseGeneration: bigint, frontier: bigint, previousCoveredFrontier: bigint, state: CurationAttemptState, inputDigest: string | undefined, lastOrdinal: number | undefined, lastStage: CurationAuditStage | undefined, terminalCode: string | undefined, auditUncertain: boolean, claimedAt: string, deadlineAt: string, finishedAt: string | undefined) {
        this._attemptId = attemptId
        this._baseGeneration = baseGeneration
        this._frontier = frontier
        this._previousCoveredFrontier = previousCoveredFrontier
        this._state = state
        this._inputDigest = inputDigest
        this._lastOrdinal = lastOrdinal
        this._lastStage = lastStage
        this._terminalCode = terminalCode
        this._auditUncertain = auditUncertain
        this._claimedAt = claimedAt
        this._deadlineAt = deadlineAt
        this._finishedAt = finishedAt
    }

    public get attemptId(): string {
        return this._attemptId;
    }
    public get baseGeneration(): bigint {
        return this._baseGeneration;
    }
    public get frontier(): bigint {
        return this._frontier;
    }
    public get previousCoveredFrontier(): bigint {
        return this._previousCoveredFrontier;
    }
    public get state(): CurationAttemptState {
        return this._state;
    }
    public get inputDigest(): string | undefined {
        return this._inputDigest;
    }
    public get lastOrdinal(): number | undefined {
        return this._lastOrdinal;
    }
    public get lastStage(): CurationAuditStage | undefined {
        return this._lastStage;
    }
    public get terminalCode(): string | undefined {
        return this._terminalCode;
    }
    public get auditUncertain(): boolean {
        return this._auditUncertain;
    }
    public get claimedAt(): string {
        return this._claimedAt;
    }
    public get deadlineAt(): string {
        return this._deadlineAt;
    }
    public get finishedAt(): string | undefined {
        return this._finishedAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            attemptId: this._attemptId,
            baseGeneration: this._baseGeneration,
            frontier: this._frontier,
            previousCoveredFrontier: this._previousCoveredFrontier,
            state: this._state,
            inputDigest: this._inputDigest !== undefined ? this._inputDigest : undefined,
            lastOrdinal: this._lastOrdinal !== undefined ? this._lastOrdinal : undefined,
            lastStage: this._lastStage !== undefined ? this._lastStage : undefined,
            terminalCode: this._terminalCode !== undefined ? this._terminalCode : undefined,
            auditUncertain: this._auditUncertain,
            claimedAt: this._claimedAt,
            deadlineAt: this._deadlineAt,
            finishedAt: this._finishedAt !== undefined ? this._finishedAt : undefined
        };
    }

    public with(overrides: {attemptId?: string; baseGeneration?: bigint; frontier?: bigint; previousCoveredFrontier?: bigint; state?: CurationAttemptState; inputDigest?: string | undefined; lastOrdinal?: number | undefined; lastStage?: CurationAuditStage | undefined; terminalCode?: string | undefined; auditUncertain?: boolean; claimedAt?: string; deadlineAt?: string; finishedAt?: string | undefined}): CurationAttemptSummary {
        return new CurationAttemptSummary(
            'attemptId' in overrides ? overrides.attemptId! : this._attemptId,
            'baseGeneration' in overrides ? overrides.baseGeneration! : this._baseGeneration,
            'frontier' in overrides ? overrides.frontier! : this._frontier,
            'previousCoveredFrontier' in overrides ? overrides.previousCoveredFrontier! : this._previousCoveredFrontier,
            'state' in overrides ? overrides.state! : this._state,
            'inputDigest' in overrides ? overrides.inputDigest! : this._inputDigest,
            'lastOrdinal' in overrides ? overrides.lastOrdinal! : this._lastOrdinal,
            'lastStage' in overrides ? overrides.lastStage! : this._lastStage,
            'terminalCode' in overrides ? overrides.terminalCode! : this._terminalCode,
            'auditUncertain' in overrides ? overrides.auditUncertain! : this._auditUncertain,
            'claimedAt' in overrides ? overrides.claimedAt! : this._claimedAt,
            'deadlineAt' in overrides ? overrides.deadlineAt! : this._deadlineAt,
            'finishedAt' in overrides ? overrides.finishedAt! : this._finishedAt
        );
    }

    public static fromPlain(obj: {attemptId: string; baseGeneration: bigint; frontier: bigint; previousCoveredFrontier: bigint; state: CurationAttemptState; inputDigest: string | undefined; lastOrdinal: number | undefined; lastStage: CurationAuditStage | undefined; terminalCode: string | undefined; auditUncertain: boolean; claimedAt: string; deadlineAt: string; finishedAt: string | undefined}): CurationAttemptSummary {
        return new CurationAttemptSummary(
            obj.attemptId,
            obj.baseGeneration,
            obj.frontier,
            obj.previousCoveredFrontier,
            obj.state,
            obj.inputDigest,
            obj.lastOrdinal,
            obj.lastStage,
            obj.terminalCode,
            obj.auditUncertain,
            obj.claimedAt,
            obj.deadlineAt,
            obj.finishedAt
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAttemptSummary.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAttemptSummary.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAttemptSummary'
    public baboonTypeIdentifier() {
        return CurationAttemptSummary.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationAttemptSummary.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationAttemptSummary.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationAttemptSummary.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationAttemptSummary_JsonCodec {
        return CurationAttemptSummary_JsonCodec.instance
    }
    public static binCodec(): CurationAttemptSummary_UEBACodec {
        return CurationAttemptSummary_UEBACodec.instance
    }
}

export class CurationAttemptSummary_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationAttemptSummary): unknown {
        if (this !== CurationAttemptSummary_JsonCodec.lazyInstance.value) {
          return CurationAttemptSummary_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "attemptId": value.attemptId,
            "baseGeneration": value.baseGeneration.toString(),
            "frontier": value.frontier.toString(),
            "previousCoveredFrontier": value.previousCoveredFrontier.toString(),
            "state": CurationAttemptState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "inputDigest": value.inputDigest === undefined ? null : value.inputDigest,
            "lastOrdinal": value.lastOrdinal === undefined ? null : value.lastOrdinal,
            "lastStage": value.lastStage === undefined ? null : CurationAuditStage_JsonCodec.instance.encode(BaboonCodecContext.Default, value.lastStage),
            "terminalCode": value.terminalCode === undefined ? null : value.terminalCode,
            "auditUncertain": value.auditUncertain,
            "claimedAt": value.claimedAt,
            "deadlineAt": value.deadlineAt,
            "finishedAt": value.finishedAt === undefined ? null : value.finishedAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationAttemptSummary {
        if (this !== CurationAttemptSummary_JsonCodec .lazyInstance.value) {
            return CurationAttemptSummary_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationAttemptSummary (
            obj["attemptId"] as string,
            BaboonJsonDecode.i64(obj["baseGeneration"]),
            BaboonJsonDecode.i64(obj["frontier"]),
            BaboonJsonDecode.i64(obj["previousCoveredFrontier"]),
            CurationAttemptState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]),
            obj["inputDigest"] === undefined || obj["inputDigest"] === null ? undefined : obj["inputDigest"] === undefined || obj["inputDigest"] === null ? undefined : obj["inputDigest"] as string,
            obj["lastOrdinal"] === undefined || obj["lastOrdinal"] === null ? undefined : obj["lastOrdinal"] === undefined || obj["lastOrdinal"] === null ? undefined : BaboonJsonDecode.i32(obj["lastOrdinal"]),
            obj["lastStage"] === undefined || obj["lastStage"] === null ? undefined : obj["lastStage"] === undefined || obj["lastStage"] === null ? undefined : CurationAuditStage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["lastStage"]),
            obj["terminalCode"] === undefined || obj["terminalCode"] === null ? undefined : obj["terminalCode"] === undefined || obj["terminalCode"] === null ? undefined : obj["terminalCode"] as string,
            obj["auditUncertain"] as boolean,
            obj["claimedAt"] as string,
            obj["deadlineAt"] as string,
            obj["finishedAt"] === undefined || obj["finishedAt"] === null ? undefined : obj["finishedAt"] === undefined || obj["finishedAt"] === null ? undefined : obj["finishedAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAttemptSummary_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAttemptSummary_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAttemptSummary'
    public baboonTypeIdentifier() {
        return CurationAttemptSummary_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAttemptSummary_JsonCodec())
    public static get instance(): CurationAttemptSummary_JsonCodec {
        return CurationAttemptSummary_JsonCodec.lazyInstance.value
    }
}

export class CurationAttemptSummary_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationAttemptSummary, writer: BaboonBinWriter): void {
        if (this !== CurationAttemptSummary_UEBACodec.lazyInstance.value) {
            CurationAttemptSummary_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI64(buffer, value.baseGeneration);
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
                
                BinTools.writeI64(buffer, value.previousCoveredFrontier);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
                if (value.inputDigest === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.inputDigest);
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
                if (value.lastOrdinal === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.lastOrdinal);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.lastStage === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                CurationAuditStage_UEBACodec.instance.encode(ctx, value.lastStage, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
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
                BinTools.writeString(buffer, value.claimedAt);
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
                BinTools.writeString(buffer, value.deadlineAt);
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
            BinTools.writeUuid(writer, value.attemptId);
            BinTools.writeI64(writer, value.baseGeneration);
            BinTools.writeI64(writer, value.frontier);
            BinTools.writeI64(writer, value.previousCoveredFrontier);
            CurationAttemptState_UEBACodec.instance.encode(ctx, value.state, writer);
            if (value.inputDigest === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.inputDigest);
            }
            if (value.lastOrdinal === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.lastOrdinal);
            }
            if (value.lastStage === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                CurationAuditStage_UEBACodec.instance.encode(ctx, value.lastStage, writer);
            }
            if (value.terminalCode === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.terminalCode);
            }
            BinTools.writeBool(writer, value.auditUncertain);
            BinTools.writeString(writer, value.claimedAt);
            BinTools.writeString(writer, value.deadlineAt);
            if (value.finishedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.finishedAt);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationAttemptSummary {
        if (this !== CurationAttemptSummary_UEBACodec .lazyInstance.value) {
            return CurationAttemptSummary_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const attemptId = BinTools.readUuid(reader);
        const baseGeneration = BinTools.readI64(reader);
        const frontier = BinTools.readI64(reader);
        const previousCoveredFrontier = BinTools.readI64(reader);
        const state = CurationAttemptState_UEBACodec.instance.decode(ctx, reader);
        const inputDigest = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const lastOrdinal = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const lastStage = (!BinTools.readBool(reader) ? undefined : CurationAuditStage_UEBACodec.instance.decode(ctx, reader));
        const terminalCode = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const auditUncertain = BinTools.readBool(reader);
        const claimedAt = BinTools.readString(reader);
        const deadlineAt = BinTools.readString(reader);
        const finishedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new CurationAttemptSummary(
            attemptId,
            baseGeneration,
            frontier,
            previousCoveredFrontier,
            state,
            inputDigest,
            lastOrdinal,
            lastStage,
            terminalCode,
            auditUncertain,
            claimedAt,
            deadlineAt,
            finishedAt,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAttemptSummary_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAttemptSummary_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAttemptSummary'
    public baboonTypeIdentifier() {
        return CurationAttemptSummary_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAttemptSummary_UEBACodec())
    public static get instance(): CurationAttemptSummary_UEBACodec {
        return CurationAttemptSummary_UEBACodec.lazyInstance.value
    }
}