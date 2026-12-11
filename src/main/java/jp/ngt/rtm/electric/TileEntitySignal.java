package jp.ngt.rtm.electric;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import jp.ngt.ngtlib.block.TileEntityPlaceable;
import jp.ngt.ngtlib.util.NGTUtil;
import jp.ngt.rtm.RTMBlock;
import jp.ngt.rtm.RTMCore;
import jp.ngt.rtm.block.tileentity.TileEntityPole;
import jp.ngt.rtm.modelpack.DataFormProvider;
import jp.ngt.rtm.modelpack.IModelSelector;
import jp.ngt.rtm.modelpack.ModelPackManager;
import jp.ngt.rtm.modelpack.ScriptExecuter;
import jp.ngt.rtm.modelpack.cfg.DataFormConfig;
import jp.ngt.rtm.modelpack.modelset.ModelSetSignal;
import jp.ngt.rtm.modelpack.modelset.ModelSetSignalClient;
import jp.ngt.rtm.modelpack.state.ResourceState;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;

public class TileEntitySignal extends TileEntityPlaceable implements IProvideElectricity, IModelSelector, DataFormProvider {
    private final ResourceState state = new ResourceState(this);
    public int blockDirection;
    private String modelName = "";
    private Block renderBlock;
    private final ScriptExecuter executer = new ScriptExecuter();

    private TileEntity origTileEntity;
    private ModelSetSignal myModelSet;
    private int signalLevel = 0;
    public int tick;

    /** falseなら元の動き (比べるためのスイッチ: -Dkaizpatch.signalUpdateOnlyOnChange=false) */
    public static boolean ONLY_ON_CHANGE = !"false".equals(System.getProperty("kaizpatch.signalUpdateOnlyOnChange"));
    /** クライアント: 地形の描き直しを一度でも頼んだか / そのときの土台のデータ */
    private boolean renderedOnce;
    /** 鯖: 最後にクライアントへ知らせた信号の強さ */
    private int notifiedLevel;
    private String lastBaseData = "";

    @Override
    public void readFromNBT(NBTTagCompound nbt) {
        if (!nbt.hasKey("blockDir")) {
            return;
        }
        super.readFromNBT(nbt);
        int prevDirection = this.blockDirection;
        Block prevBlock = this.renderBlock;
        String prevModel = this.modelName;
        this.blockDirection = nbt.getInteger("blockDir");
        this.signalLevel = nbt.getInteger("Signal");
        this.notifiedLevel = this.signalLevel;
        String s = nbt.getString("modelName");
        if (!ONLY_ON_CHANGE || !s.equals(this.modelName) || this.myModelSet == null) {
            this.setModelName(s);
        }
        this.renderBlock = Block.getBlockFromName(nbt.getString("blockName"));
        this.getResourceState().readFromNBT(nbt.getCompoundTag("State"));

        if (this.worldObj != null && this.worldObj.isRemote) {
            //地形の描き直しは、地形に描かれる部分 (元のブロック・向き・モデル・土台) が変わったときだけにする。
            //信号の強さや表示の中身は装置の描画 (毎フレーム) で描かれるので、描き直しは要らない。
            //(元は受け取るたびに描き直していて、表示の中身を毎 tick 書き換える発車表示などの近くで、地形の描き直しが続いていた)
            String base = nbt.hasKey("BaseBlockData") ? nbt.getCompoundTag("BaseBlockData").toString() : "";
            if (!ONLY_ON_CHANGE || !this.renderedOnce || prevDirection != this.blockDirection || prevBlock != this.renderBlock
                    || !prevModel.equals(this.modelName) || !base.equals(this.lastBaseData)) {
                this.renderedOnce = true;
                this.lastBaseData = base;
                this.worldObj.markBlockForUpdate(this.xCoord, this.yCoord, this.zCoord);//描画の更新
            }
        }

        if (nbt.hasKey("BaseBlockData")) {
            this.origTileEntity = TileEntity.createAndLoadEntity(nbt.getCompoundTag("BaseBlockData"));
        }
    }

    @Override
    public void writeToNBT(NBTTagCompound nbt) {
        super.writeToNBT(nbt);
        nbt.setInteger("blockDir", this.blockDirection);
        nbt.setInteger("Signal", this.signalLevel);
        nbt.setString("modelName", this.modelName);
        String s = Block.blockRegistry.getNameForObject(this.renderBlock);
        nbt.setString("blockName", s == null ? "" : s);
        nbt.setTag("State", this.getResourceState().writeToNBT());

        if (this.origTileEntity != null) {
            NBTTagCompound nbt2 = new NBTTagCompound();
            this.origTileEntity.writeToNBT(nbt2);
            nbt.setTag("BaseBlockData", nbt2);
        }
    }

    @Override
    public void updateEntity() {
        super.updateEntity();

        ++this.tick;
        if (this.tick == Integer.MAX_VALUE) {
            this.tick = 0;
        }

        if (!this.getWorldObj().isRemote) {
            if (ONLY_ON_CHANGE && this.signalLevel != this.notifiedLevel) {
                this.notifiedLevel = this.signalLevel;
                this.markDirty();
                this.worldObj.markBlockForUpdate(this.xCoord, this.yCoord, this.zCoord);
            }
            this.executer.execScript(this);

            if (this.renderBlock == RTMBlock.linePole && this.origTileEntity == null) {
                TileEntityPole tileEntity = new TileEntityPole();
                String modelName = TileEntityPole.getFixedModelName(this.getBlockMetadata());
                tileEntity.setModelNameNoSync(modelName);
                this.origTileEntity = tileEntity;
                this.markDirty();
                this.worldObj.markBlockForUpdate(this.xCoord, this.yCoord, this.zCoord);
            }
        }
    }

    @Override
    public int getElectricity() {
        return 0;
    }

    @Override
    public void setElectricity(int x, int y, int z, int level) {
        if (!this.worldObj.isRemote) {
            ModelSetSignal modelSet = this.getModelSet();
            if (level > modelSet.maxSignalLevel) {
                level = modelSet.maxSignalLevel;
            }
            //クライアントへ知らせるのは、毎 tick の処理 (updateEntity) で前に知らせた強さと違うときだけにする。
            //(SignalController などが 1 tick に 2 回、別の強さを書き込むので、書くたびに知らせると毎 tick 装置の更新パケットが
            // 見ている人全員へ飛び、受け取ったクライアントでは地形の描き直しが起きていた)
            if (ONLY_ON_CHANGE) {
                this.signalLevel = level;
                return;
            }
            this.signalLevel = level;
            this.markDirty();
            this.worldObj.markBlockForUpdate(this.xCoord, this.yCoord, this.zCoord);
        }
    }

    /**
     * @param par1 元のブロック
     * @param par2 信号機の設置されてる面
     */
    public void setSignalProperty(String name, Block par1, int par2, EntityPlayer player, TileEntity tileEntity) {
        this.renderBlock = par1;
        this.origTileEntity = tileEntity;
        this.blockDirection = par2;
        this.modelName = name;
        this.setRotation(player, player.isSneaking() ? 1.0F : 15.0F, false);
        this.markDirty();
        this.worldObj.markBlockForUpdate(this.xCoord, this.yCoord, this.zCoord);
    }

    public TileEntity getOrigTileEntity() {
        return this.origTileEntity;
    }

    @SideOnly(Side.CLIENT)
    public float getBlockDirection() {
        return (float) this.blockDirection * 90.0F;
    }

    public int getSignal() {
        return this.signalLevel;
    }

    @Deprecated
    @SideOnly(Side.CLIENT)
    public void setSignal(int par1) {
        this.signalLevel = par1;
    }

    public Block getRenderBlock()//Block破壊時にも呼び出し(Server)
    {
        if (this.renderBlock == null) {
            return RTMBlock.linePole;
        }
        return this.renderBlock;
    }

    /**
     * Block破壊時呼び出し
     */
    public void setOrigBlock() {
        Block block = this.getRenderBlock();
        int meta = this.getBlockMetadata();
        this.getWorldObj().setBlock(this.xCoord, this.yCoord, this.zCoord, block, meta, 3);

        TileEntity tile = this.getWorldObj().getTileEntity(this.xCoord, this.yCoord, this.zCoord);
        if (this.origTileEntity != null && tile != null) {
            NBTTagCompound nbt = new NBTTagCompound();
            this.origTileEntity.writeToNBT(nbt);
            tile.readFromNBT(nbt);
        }
    }

    public ModelSetSignal getModelSet() {
        if (this.myModelSet == null || this.myModelSet.isDummy()) {
            this.myModelSet = ModelPackManager.INSTANCE.getModelSet("ModelSignal", this.modelName);
            if (!this.myModelSet.isDummy()) {
                this.myModelSet.dataFormatter.initDataMap(this.getResourceState().getDataMap());
            }
            if (this.worldObj != null && !this.worldObj.isRemote) {
                this.worldObj.markBlockForUpdate(this.xCoord, this.yCoord, this.zCoord);
            }
        }
        return this.myModelSet;
    }

    @SideOnly(Side.CLIENT)
    @Override
    public boolean shouldRenderInPass(int pass) {
        ModelSetSignalClient modelSet = (ModelSetSignalClient) this.getModelSet();
        return pass == 0 || (modelSet.model.light || modelSet.model.alphaBlend) && pass >= 1;
    }

    @Override
    @SideOnly(Side.CLIENT)
    public double getMaxRenderDistanceSquared() {
        return NGTUtil.getChunkLoadDistanceSq();
    }

    @Override
    @SideOnly(Side.CLIENT)
    public AxisAlignedBB getRenderBoundingBox() {
        return AxisAlignedBB.getBoundingBox(0, 0, 0, 1, 2, 1)
                .offset(this.xCoord, this.yCoord, this.zCoord)
                .offset(this.getOffsetX(), this.getOffsetY(), this.getOffsetZ());
    }

    @Override
    public DataFormConfig getDataFormConfig() {
        return this.getModelSet().getConfig().customForm;
    }

    @Override
    public String getDataFormPermission() {
        return RTMCore.CHANGE_MODEL;
    }

    @Override
    public String getModelType() {
        return "ModelSignal";
    }

    @Override
    public String getModelName() {
        return this.modelName;
    }

    @Override
    public void setModelName(String par1) {
        this.modelName = par1;
        this.myModelSet = null;
        if (this.worldObj != null && !this.worldObj.isRemote) {
            this.markDirty();
            this.worldObj.markBlockForUpdate(this.xCoord, this.yCoord, this.zCoord);
        }
    }

    @Override
    public int[] getPos() {
        return new int[]{this.xCoord, this.yCoord, this.zCoord};
    }

    @Override
    public boolean closeGui(String par1, ResourceState par2) {
        return true;
    }

    @Override
    public ResourceState getResourceState() {
        return this.state;
    }
}
