import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActivityJobWaiting, ActivityJobWaiting_JsonCodec, ActivityJobWaiting_UEBACodec} from './ActivityJobWaiting.js'

export class ActivityJobClaimOrder implements BaboonGeneratedLatest {
    private readonly _jobId: string;
    private readonly _waitingSince: string | undefined;
    private readonly _bulk: boolean | undefined;
    private readonly _waiting: ActivityJobWaiting | undefined;
    private readonly _ahead: bigint | undefined;

    constructor(jobId: string, waitingSince: string | undefined, bulk: boolean | undefined, waiting: ActivityJobWaiting | undefined, ahead: bigint | undefined) {
        this._jobId = jobId
        this._waitingSince = waitingSince
        this._bulk = bulk
        this._waiting = waiting
        this._ahead = ahead
    }

    public get jobId(): string {
        return this._jobId;
    }
    public get waitingSince(): string | undefined {
        return this._waitingSince;
    }
    public get bulk(): boolean | undefined {
        return this._bulk;
    }
    public get waiting(): ActivityJobWaiting | undefined {
        return this._waiting;
    }
    public get ahead(): bigint | undefined {
        return this._ahead;
    }

    public toJSON(): Record<string, unknown> {
        return {
            jobId: this._jobId,
            waitingSince: this._waitingSince !== undefined ? this._waitingSince : undefined,
            bulk: this._bulk !== undefined ? this._bulk : undefined,
            waiting: this._waiting !== undefined ? this._waiting : undefined,
            ahead: this._ahead !== undefined ? this._ahead : undefined
        };
    }

    public with(overrides: {jobId?: string; waitingSince?: string | undefined; bulk?: boolean | undefined; waiting?: ActivityJobWaiting | undefined; ahead?: bigint | undefined}): ActivityJobClaimOrder {
        return new ActivityJobClaimOrder(
            'jobId' in overrides ? overrides.jobId! : this._jobId,
            'waitingSince' in overrides ? overrides.waitingSince! : this._waitingSince,
            'bulk' in overrides ? overrides.bulk! : this._bulk,
            'waiting' in overrides ? overrides.waiting! : this._waiting,
            'ahead' in overrides ? overrides.ahead! : this._ahead
        );
    }

    public static fromPlain(obj: {jobId: string; waitingSince: string | undefined; bulk: boolean | undefined; waiting: ActivityJobWaiting | undefined; ahead: bigint | undefined}): ActivityJobClaimOrder {
        return new ActivityJobClaimOrder(
            obj.jobId,
            obj.waitingSince,
            obj.bulk,
            obj.waiting,
            obj.ahead
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobClaimOrder.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobClaimOrder.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobClaimOrder'
    public baboonTypeIdentifier() {
        return ActivityJobClaimOrder.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ActivityJobClaimOrder.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ActivityJobClaimOrder.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ActivityJobClaimOrder.BaboonMinReaderVersions
    }
    public static jsonCodec(): ActivityJobClaimOrder_JsonCodec {
        return ActivityJobClaimOrder_JsonCodec.instance
    }
    public static binCodec(): ActivityJobClaimOrder_UEBACodec {
        return ActivityJobClaimOrder_UEBACodec.instance
    }
}

export class ActivityJobClaimOrder_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobClaimOrder): unknown {
        if (this !== ActivityJobClaimOrder_JsonCodec.lazyInstance.value) {
          return ActivityJobClaimOrder_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "jobId": value.jobId,
            "waitingSince": value.waitingSince === undefined ? null : value.waitingSince,
            "bulk": value.bulk === undefined ? null : value.bulk,
            "waiting": value.waiting === undefined ? null : ActivityJobWaiting_JsonCodec.instance.encode(BaboonCodecContext.Default, value.waiting),
            "ahead": value.ahead === undefined ? null : value.ahead.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityJobClaimOrder {
        if (this !== ActivityJobClaimOrder_JsonCodec .lazyInstance.value) {
            return ActivityJobClaimOrder_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ActivityJobClaimOrder (
            obj["jobId"] as string,
            obj["waitingSince"] === undefined || obj["waitingSince"] === null ? undefined : obj["waitingSince"] === undefined || obj["waitingSince"] === null ? undefined : obj["waitingSince"] as string,
            obj["bulk"] === undefined || obj["bulk"] === null ? undefined : obj["bulk"] === undefined || obj["bulk"] === null ? undefined : obj["bulk"] as boolean,
            obj["waiting"] === undefined || obj["waiting"] === null ? undefined : obj["waiting"] === undefined || obj["waiting"] === null ? undefined : ActivityJobWaiting_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["waiting"]),
            obj["ahead"] === undefined || obj["ahead"] === null ? undefined : obj["ahead"] === undefined || obj["ahead"] === null ? undefined : BaboonJsonDecode.i64(obj["ahead"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobClaimOrder_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobClaimOrder_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobClaimOrder'
    public baboonTypeIdentifier() {
        return ActivityJobClaimOrder_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobClaimOrder_JsonCodec())
    public static get instance(): ActivityJobClaimOrder_JsonCodec {
        return ActivityJobClaimOrder_JsonCodec.lazyInstance.value
    }
}

export class ActivityJobClaimOrder_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobClaimOrder, writer: BaboonBinWriter): void {
        if (this !== ActivityJobClaimOrder_UEBACodec.lazyInstance.value) {
            ActivityJobClaimOrder_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.jobId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.waitingSince === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.waitingSince);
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
                if (value.bulk === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.bulk);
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
                if (value.waiting === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ActivityJobWaiting_UEBACodec.instance.encode(ctx, value.waiting, buffer);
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
                if (value.ahead === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.ahead);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.jobId);
            if (value.waitingSince === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.waitingSince);
            }
            if (value.bulk === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.bulk);
            }
            if (value.waiting === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ActivityJobWaiting_UEBACodec.instance.encode(ctx, value.waiting, writer);
            }
            if (value.ahead === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.ahead);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityJobClaimOrder {
        if (this !== ActivityJobClaimOrder_UEBACodec .lazyInstance.value) {
            return ActivityJobClaimOrder_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const jobId = BinTools.readUuid(reader);
        const waitingSince = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const bulk = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        const waiting = (!BinTools.readBool(reader) ? undefined : ActivityJobWaiting_UEBACodec.instance.decode(ctx, reader));
        const ahead = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        return new ActivityJobClaimOrder(
            jobId,
            waitingSince,
            bulk,
            waiting,
            ahead,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobClaimOrder_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobClaimOrder_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobClaimOrder'
    public baboonTypeIdentifier() {
        return ActivityJobClaimOrder_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobClaimOrder_UEBACodec())
    public static get instance(): ActivityJobClaimOrder_UEBACodec {
        return ActivityJobClaimOrder_UEBACodec.lazyInstance.value
    }
}