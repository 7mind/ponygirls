import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class OwnerReindexPlan implements BaboonGeneratedLatest {
    private readonly _currentTargetProfile: string;
    private readonly _targetProfile: string;
    private readonly _selectionHash: string;
    private readonly _heads: bigint;
    private readonly _alreadyCurrent: bigint;
    private readonly _replacements: bigint;

    constructor(currentTargetProfile: string, targetProfile: string, selectionHash: string, heads: bigint, alreadyCurrent: bigint, replacements: bigint) {
        this._currentTargetProfile = currentTargetProfile
        this._targetProfile = targetProfile
        this._selectionHash = selectionHash
        this._heads = heads
        this._alreadyCurrent = alreadyCurrent
        this._replacements = replacements
    }

    public get currentTargetProfile(): string {
        return this._currentTargetProfile;
    }
    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get selectionHash(): string {
        return this._selectionHash;
    }
    public get heads(): bigint {
        return this._heads;
    }
    public get alreadyCurrent(): bigint {
        return this._alreadyCurrent;
    }
    public get replacements(): bigint {
        return this._replacements;
    }

    public toJSON(): Record<string, unknown> {
        return {
            currentTargetProfile: this._currentTargetProfile,
            targetProfile: this._targetProfile,
            selectionHash: this._selectionHash,
            heads: this._heads,
            alreadyCurrent: this._alreadyCurrent,
            replacements: this._replacements
        };
    }

    public with(overrides: {currentTargetProfile?: string; targetProfile?: string; selectionHash?: string; heads?: bigint; alreadyCurrent?: bigint; replacements?: bigint}): OwnerReindexPlan {
        return new OwnerReindexPlan(
            'currentTargetProfile' in overrides ? overrides.currentTargetProfile! : this._currentTargetProfile,
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'selectionHash' in overrides ? overrides.selectionHash! : this._selectionHash,
            'heads' in overrides ? overrides.heads! : this._heads,
            'alreadyCurrent' in overrides ? overrides.alreadyCurrent! : this._alreadyCurrent,
            'replacements' in overrides ? overrides.replacements! : this._replacements
        );
    }

    public static fromPlain(obj: {currentTargetProfile: string; targetProfile: string; selectionHash: string; heads: bigint; alreadyCurrent: bigint; replacements: bigint}): OwnerReindexPlan {
        return new OwnerReindexPlan(
            obj.currentTargetProfile,
            obj.targetProfile,
            obj.selectionHash,
            obj.heads,
            obj.alreadyCurrent,
            obj.replacements
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return OwnerReindexPlan.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return OwnerReindexPlan.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#OwnerReindexPlan'
    public baboonTypeIdentifier() {
        return OwnerReindexPlan.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return OwnerReindexPlan.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return OwnerReindexPlan.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return OwnerReindexPlan.BaboonMinReaderVersions
    }
    public static jsonCodec(): OwnerReindexPlan_JsonCodec {
        return OwnerReindexPlan_JsonCodec.instance
    }
    public static binCodec(): OwnerReindexPlan_UEBACodec {
        return OwnerReindexPlan_UEBACodec.instance
    }
}

export class OwnerReindexPlan_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: OwnerReindexPlan): unknown {
        if (this !== OwnerReindexPlan_JsonCodec.lazyInstance.value) {
          return OwnerReindexPlan_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "currentTargetProfile": value.currentTargetProfile,
            "targetProfile": value.targetProfile,
            "selectionHash": value.selectionHash,
            "heads": value.heads.toString(),
            "alreadyCurrent": value.alreadyCurrent.toString(),
            "replacements": value.replacements.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): OwnerReindexPlan {
        if (this !== OwnerReindexPlan_JsonCodec .lazyInstance.value) {
            return OwnerReindexPlan_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new OwnerReindexPlan (
            obj["currentTargetProfile"] as string,
            obj["targetProfile"] as string,
            obj["selectionHash"] as string,
            BaboonJsonDecode.i64(obj["heads"]),
            BaboonJsonDecode.i64(obj["alreadyCurrent"]),
            BaboonJsonDecode.i64(obj["replacements"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return OwnerReindexPlan_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return OwnerReindexPlan_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#OwnerReindexPlan'
    public baboonTypeIdentifier() {
        return OwnerReindexPlan_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OwnerReindexPlan_JsonCodec())
    public static get instance(): OwnerReindexPlan_JsonCodec {
        return OwnerReindexPlan_JsonCodec.lazyInstance.value
    }
}

export class OwnerReindexPlan_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: OwnerReindexPlan, writer: BaboonBinWriter): void {
        if (this !== OwnerReindexPlan_UEBACodec.lazyInstance.value) {
            OwnerReindexPlan_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.currentTargetProfile);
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
                BinTools.writeString(buffer, value.targetProfile);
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
                BinTools.writeString(buffer, value.selectionHash);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.heads);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.alreadyCurrent);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.replacements);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.currentTargetProfile);
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeString(writer, value.selectionHash);
            BinTools.writeI64(writer, value.heads);
            BinTools.writeI64(writer, value.alreadyCurrent);
            BinTools.writeI64(writer, value.replacements);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): OwnerReindexPlan {
        if (this !== OwnerReindexPlan_UEBACodec .lazyInstance.value) {
            return OwnerReindexPlan_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const currentTargetProfile = BinTools.readString(reader);
        const targetProfile = BinTools.readString(reader);
        const selectionHash = BinTools.readString(reader);
        const heads = BinTools.readI64(reader);
        const alreadyCurrent = BinTools.readI64(reader);
        const replacements = BinTools.readI64(reader);
        return new OwnerReindexPlan(
            currentTargetProfile,
            targetProfile,
            selectionHash,
            heads,
            alreadyCurrent,
            replacements,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return OwnerReindexPlan_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return OwnerReindexPlan_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#OwnerReindexPlan'
    public baboonTypeIdentifier() {
        return OwnerReindexPlan_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OwnerReindexPlan_UEBACodec())
    public static get instance(): OwnerReindexPlan_UEBACodec {
        return OwnerReindexPlan_UEBACodec.lazyInstance.value
    }
}