import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class CapsuleChange implements BaboonGeneratedLatest {
    private readonly _previous: Ref | undefined;
    private readonly _current: Ref | undefined;
    private readonly _account: Ref;
    private readonly _reason: string | undefined;
    private readonly _basis: Array<Ref>;
    private readonly _humanBasis: Array<Ref>;

    constructor(previous: Ref | undefined, current: Ref | undefined, account: Ref, reason: string | undefined, basis: Array<Ref>, humanBasis: Array<Ref>) {
        this._previous = previous
        this._current = current
        this._account = account
        this._reason = reason
        this._basis = basis
        this._humanBasis = humanBasis
    }

    public get previous(): Ref | undefined {
        return this._previous;
    }
    public get current(): Ref | undefined {
        return this._current;
    }
    public get account(): Ref {
        return this._account;
    }
    public get reason(): string | undefined {
        return this._reason;
    }
    public get basis(): Array<Ref> {
        return this._basis;
    }
    public get humanBasis(): Array<Ref> {
        return this._humanBasis;
    }

    public toJSON(): Record<string, unknown> {
        return {
            previous: this._previous !== undefined ? this._previous : undefined,
            current: this._current !== undefined ? this._current : undefined,
            account: this._account,
            reason: this._reason !== undefined ? this._reason : undefined,
            basis: this._basis,
            humanBasis: this._humanBasis
        };
    }

    public with(overrides: {previous?: Ref | undefined; current?: Ref | undefined; account?: Ref; reason?: string | undefined; basis?: Array<Ref>; humanBasis?: Array<Ref>}): CapsuleChange {
        return new CapsuleChange(
            'previous' in overrides ? overrides.previous! : this._previous,
            'current' in overrides ? overrides.current! : this._current,
            'account' in overrides ? overrides.account! : this._account,
            'reason' in overrides ? overrides.reason! : this._reason,
            'basis' in overrides ? overrides.basis! : this._basis,
            'humanBasis' in overrides ? overrides.humanBasis! : this._humanBasis
        );
    }

    public static fromPlain(obj: {previous: Ref | undefined; current: Ref | undefined; account: Ref; reason: string | undefined; basis: Array<Ref>; humanBasis: Array<Ref>}): CapsuleChange {
        return new CapsuleChange(
            obj.previous,
            obj.current,
            obj.account,
            obj.reason,
            obj.basis,
            obj.humanBasis
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleChange.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleChange.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleChange'
    public baboonTypeIdentifier() {
        return CapsuleChange.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CapsuleChange.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CapsuleChange.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CapsuleChange.BaboonMinReaderVersions
    }
    public static jsonCodec(): CapsuleChange_JsonCodec {
        return CapsuleChange_JsonCodec.instance
    }
    public static binCodec(): CapsuleChange_UEBACodec {
        return CapsuleChange_UEBACodec.instance
    }
}

export class CapsuleChange_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleChange): unknown {
        if (this !== CapsuleChange_JsonCodec.lazyInstance.value) {
          return CapsuleChange_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "previous": value.previous === undefined ? null : Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.previous),
            "current": value.current === undefined ? null : Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.current),
            "account": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.account),
            "reason": value.reason === undefined ? null : value.reason,
            "basis": Array.from(value.basis).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "humanBasis": Array.from(value.humanBasis).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CapsuleChange {
        if (this !== CapsuleChange_JsonCodec .lazyInstance.value) {
            return CapsuleChange_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CapsuleChange (
            obj["previous"] === undefined || obj["previous"] === null ? undefined : obj["previous"] === undefined || obj["previous"] === null ? undefined : Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["previous"]),
            obj["current"] === undefined || obj["current"] === null ? undefined : obj["current"] === undefined || obj["current"] === null ? undefined : Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["current"]),
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["account"]),
            obj["reason"] === undefined || obj["reason"] === null ? undefined : obj["reason"] === undefined || obj["reason"] === null ? undefined : obj["reason"] as string,
            (obj["basis"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["humanBasis"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleChange_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleChange_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleChange'
    public baboonTypeIdentifier() {
        return CapsuleChange_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleChange_JsonCodec())
    public static get instance(): CapsuleChange_JsonCodec {
        return CapsuleChange_JsonCodec.lazyInstance.value
    }
}

export class CapsuleChange_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleChange, writer: BaboonBinWriter): void {
        if (this !== CapsuleChange_UEBACodec.lazyInstance.value) {
            CapsuleChange_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.previous === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Ref_UEBACodec.instance.encode(ctx, value.previous, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([22, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.current === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Ref_UEBACodec.instance.encode(ctx, value.current, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([22, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.account, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.reason === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.reason);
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
                BinTools.writeI32(buffer, Array.from(value.basis).length);
            for (const item of value.basis) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.humanBasis).length);
            for (const item of value.humanBasis) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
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
            if (value.previous === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Ref_UEBACodec.instance.encode(ctx, value.previous, writer);
            }
            if (value.current === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Ref_UEBACodec.instance.encode(ctx, value.current, writer);
            }
            Ref_UEBACodec.instance.encode(ctx, value.account, writer);
            if (value.reason === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.reason);
            }
            BinTools.writeI32(writer, Array.from(value.basis).length);
            for (const item of value.basis) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.humanBasis).length);
            for (const item of value.humanBasis) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CapsuleChange {
        if (this !== CapsuleChange_UEBACodec .lazyInstance.value) {
            return CapsuleChange_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const previous = (!BinTools.readBool(reader) ? undefined : Ref_UEBACodec.instance.decode(ctx, reader));
        const current = (!BinTools.readBool(reader) ? undefined : Ref_UEBACodec.instance.decode(ctx, reader));
        const account = Ref_UEBACodec.instance.decode(ctx, reader);
        const reason = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const basis = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const humanBasis = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        return new CapsuleChange(
            previous,
            current,
            account,
            reason,
            basis,
            humanBasis,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleChange_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleChange_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleChange'
    public baboonTypeIdentifier() {
        return CapsuleChange_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleChange_UEBACodec())
    public static get instance(): CapsuleChange_UEBACodec {
        return CapsuleChange_UEBACodec.lazyInstance.value
    }
}