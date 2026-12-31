import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActivityClaimOrder, ActivityClaimOrder_JsonCodec, ActivityClaimOrder_UEBACodec} from './ActivityClaimOrder.js'
import {ActivityClassQueue, ActivityClassQueue_JsonCodec, ActivityClassQueue_UEBACodec} from './ActivityClassQueue.js'

export class ActivityQueue implements BaboonGeneratedLatest {
    private readonly _claimOrder: ActivityClaimOrder;
    private readonly _fresh: ActivityClassQueue;
    private readonly _bulk: ActivityClassQueue;
    private readonly _unclassified: ActivityClassQueue;
    private readonly _awaitingLarge: bigint;
    private readonly _largeAhead: bigint | undefined;
    private readonly _activeRunning: bigint;

    constructor(claimOrder: ActivityClaimOrder, fresh: ActivityClassQueue, bulk: ActivityClassQueue, unclassified: ActivityClassQueue, awaitingLarge: bigint, largeAhead: bigint | undefined, activeRunning: bigint) {
        this._claimOrder = claimOrder
        this._fresh = fresh
        this._bulk = bulk
        this._unclassified = unclassified
        this._awaitingLarge = awaitingLarge
        this._largeAhead = largeAhead
        this._activeRunning = activeRunning
    }

    public get claimOrder(): ActivityClaimOrder {
        return this._claimOrder;
    }
    public get fresh(): ActivityClassQueue {
        return this._fresh;
    }
    public get bulk(): ActivityClassQueue {
        return this._bulk;
    }
    public get unclassified(): ActivityClassQueue {
        return this._unclassified;
    }
    public get awaitingLarge(): bigint {
        return this._awaitingLarge;
    }
    public get largeAhead(): bigint | undefined {
        return this._largeAhead;
    }
    public get activeRunning(): bigint {
        return this._activeRunning;
    }

    public toJSON(): Record<string, unknown> {
        return {
            claimOrder: this._claimOrder,
            fresh: this._fresh,
            bulk: this._bulk,
            unclassified: this._unclassified,
            awaitingLarge: this._awaitingLarge,
            largeAhead: this._largeAhead !== undefined ? this._largeAhead : undefined,
            activeRunning: this._activeRunning
        };
    }

    public with(overrides: {claimOrder?: ActivityClaimOrder; fresh?: ActivityClassQueue; bulk?: ActivityClassQueue; unclassified?: ActivityClassQueue; awaitingLarge?: bigint; largeAhead?: bigint | undefined; activeRunning?: bigint}): ActivityQueue {
        return new ActivityQueue(
            'claimOrder' in overrides ? overrides.claimOrder! : this._claimOrder,
            'fresh' in overrides ? overrides.fresh! : this._fresh,
            'bulk' in overrides ? overrides.bulk! : this._bulk,
            'unclassified' in overrides ? overrides.unclassified! : this._unclassified,
            'awaitingLarge' in overrides ? overrides.awaitingLarge! : this._awaitingLarge,
            'largeAhead' in overrides ? overrides.largeAhead! : this._largeAhead,
            'activeRunning' in overrides ? overrides.activeRunning! : this._activeRunning
        );
    }

    public static fromPlain(obj: {claimOrder: ActivityClaimOrder; fresh: ActivityClassQueue; bulk: ActivityClassQueue; unclassified: ActivityClassQueue; awaitingLarge: bigint; largeAhead: bigint | undefined; activeRunning: bigint}): ActivityQueue {
        return new ActivityQueue(
            obj.claimOrder,
            obj.fresh,
            obj.bulk,
            obj.unclassified,
            obj.awaitingLarge,
            obj.largeAhead,
            obj.activeRunning
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityQueue.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityQueue.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityQueue'
    public baboonTypeIdentifier() {
        return ActivityQueue.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ActivityQueue.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ActivityQueue.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ActivityQueue.BaboonMinReaderVersions
    }
    public static jsonCodec(): ActivityQueue_JsonCodec {
        return ActivityQueue_JsonCodec.instance
    }
    public static binCodec(): ActivityQueue_UEBACodec {
        return ActivityQueue_UEBACodec.instance
    }
}

export class ActivityQueue_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityQueue): unknown {
        if (this !== ActivityQueue_JsonCodec.lazyInstance.value) {
          return ActivityQueue_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "claimOrder": ActivityClaimOrder_JsonCodec.instance.encode(BaboonCodecContext.Default, value.claimOrder),
            "fresh": ActivityClassQueue_JsonCodec.instance.encode(BaboonCodecContext.Default, value.fresh),
            "bulk": ActivityClassQueue_JsonCodec.instance.encode(BaboonCodecContext.Default, value.bulk),
            "unclassified": ActivityClassQueue_JsonCodec.instance.encode(BaboonCodecContext.Default, value.unclassified),
            "awaitingLarge": value.awaitingLarge.toString(),
            "largeAhead": value.largeAhead === undefined ? null : value.largeAhead.toString(),
            "activeRunning": value.activeRunning.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityQueue {
        if (this !== ActivityQueue_JsonCodec .lazyInstance.value) {
            return ActivityQueue_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ActivityQueue (
            ActivityClaimOrder_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["claimOrder"]),
            ActivityClassQueue_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["fresh"]),
            ActivityClassQueue_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["bulk"]),
            ActivityClassQueue_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["unclassified"]),
            BaboonJsonDecode.i64(obj["awaitingLarge"]),
            obj["largeAhead"] === undefined || obj["largeAhead"] === null ? undefined : obj["largeAhead"] === undefined || obj["largeAhead"] === null ? undefined : BaboonJsonDecode.i64(obj["largeAhead"]),
            BaboonJsonDecode.i64(obj["activeRunning"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityQueue_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityQueue_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityQueue'
    public baboonTypeIdentifier() {
        return ActivityQueue_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityQueue_JsonCodec())
    public static get instance(): ActivityQueue_JsonCodec {
        return ActivityQueue_JsonCodec.lazyInstance.value
    }
}

export class ActivityQueue_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityQueue, writer: BaboonBinWriter): void {
        if (this !== ActivityQueue_UEBACodec.lazyInstance.value) {
            ActivityQueue_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                ActivityClaimOrder_UEBACodec.instance.encode(ctx, value.claimOrder, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ActivityClassQueue_UEBACodec.instance.encode(ctx, value.fresh, buffer);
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
                ActivityClassQueue_UEBACodec.instance.encode(ctx, value.bulk, buffer);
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
                ActivityClassQueue_UEBACodec.instance.encode(ctx, value.unclassified, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.awaitingLarge);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.largeAhead === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.largeAhead);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.activeRunning);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ActivityClaimOrder_UEBACodec.instance.encode(ctx, value.claimOrder, writer);
            ActivityClassQueue_UEBACodec.instance.encode(ctx, value.fresh, writer);
            ActivityClassQueue_UEBACodec.instance.encode(ctx, value.bulk, writer);
            ActivityClassQueue_UEBACodec.instance.encode(ctx, value.unclassified, writer);
            BinTools.writeI64(writer, value.awaitingLarge);
            if (value.largeAhead === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.largeAhead);
            }
            BinTools.writeI64(writer, value.activeRunning);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityQueue {
        if (this !== ActivityQueue_UEBACodec .lazyInstance.value) {
            return ActivityQueue_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const claimOrder = ActivityClaimOrder_UEBACodec.instance.decode(ctx, reader);
        const fresh = ActivityClassQueue_UEBACodec.instance.decode(ctx, reader);
        const bulk = ActivityClassQueue_UEBACodec.instance.decode(ctx, reader);
        const unclassified = ActivityClassQueue_UEBACodec.instance.decode(ctx, reader);
        const awaitingLarge = BinTools.readI64(reader);
        const largeAhead = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const activeRunning = BinTools.readI64(reader);
        return new ActivityQueue(
            claimOrder,
            fresh,
            bulk,
            unclassified,
            awaitingLarge,
            largeAhead,
            activeRunning,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityQueue_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityQueue_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityQueue'
    public baboonTypeIdentifier() {
        return ActivityQueue_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityQueue_UEBACodec())
    public static get instance(): ActivityQueue_UEBACodec {
        return ActivityQueue_UEBACodec.lazyInstance.value
    }
}